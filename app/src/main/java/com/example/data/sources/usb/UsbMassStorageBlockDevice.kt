package com.example.data.sources.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.util.LruCache
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger

/**
 * Random-access block device abstraction shared by USB Host Mass Storage, partition slices,
 * and decrypted BitLocker / APFS volume layers.
 */
interface BlockDevice : Closeable {
    val blockSize: Int
    val totalBlocks: Long
    val sizeBytes: Long get() = totalBlocks * blockSize.toLong()
    val isWritable: Boolean get() = false

    @Throws(IOException::class)
    fun readAt(byteOffset: Long, dst: ByteArray, dstOffset: Int, length: Int): Int

    @Throws(IOException::class)
    fun readExact(byteOffset: Long, length: Int): ByteArray {
        val out = ByteArray(length)
        var done = 0
        while (done < length) {
            val n = readAt(byteOffset + done, out, done, length - done)
            if (n <= 0) throw IOException("Disk sonuna erken ulaşıldı (okunan=$done, beklenen=$length)")
            done += n
        }
        return out
    }

    @Throws(IOException::class)
    fun writeAt(byteOffset: Long, src: ByteArray, srcOffset: Int = 0, length: Int = src.size - srcOffset) {
        throw IOException("Bu blok aygıtı salt okunurdur.")
    }

    @Throws(IOException::class)
    fun writeExact(byteOffset: Long, data: ByteArray) {
        if (data.isNotEmpty()) {
            writeAt(byteOffset, data, 0, data.size)
        }
    }

    @Throws(IOException::class)
    fun flush() = Unit
}

/**
 * Zero-copy partition window over an underlying [BlockDevice].
 */
class PartitionSliceBlockDevice(
    private val parent: BlockDevice,
    val startByteOffset: Long,
    override val sizeBytes: Long,
    override val blockSize: Int = parent.blockSize
) : BlockDevice {
    override val totalBlocks: Long = sizeBytes / blockSize.toLong()
    override val isWritable: Boolean get() = parent.isWritable

    override fun readAt(byteOffset: Long, dst: ByteArray, dstOffset: Int, length: Int): Int {
        if (byteOffset < 0L || byteOffset >= sizeBytes || length <= 0) return -1
        val toRead = minOf(length.toLong(), sizeBytes - byteOffset).toInt()
        return parent.readAt(startByteOffset + byteOffset, dst, dstOffset, toRead)
    }

    override fun writeAt(byteOffset: Long, src: ByteArray, srcOffset: Int, length: Int) {
        if (length <= 0) return
        if (byteOffset < 0L || byteOffset + length.toLong() > sizeBytes) {
            throw IOException("Disk bölümü sınırları dışına yazma girişimi engellendi.")
        }
        parent.writeAt(startByteOffset + byteOffset, src, srcOffset, length)
    }

    override fun flush() {
        parent.flush()
    }

    override fun close() {
        // Parent owns the USB handle lifecycle
    }
}

/**
 * Pure-Kotlin Android USB Host Mass Storage (Bulk-Only Transport / SCSI Transparent Command Set)
 * block device reader with LRU chunk caching for responsive filesystem browsing and video streaming.
 */
class UsbMassStorageBlockDevice private constructor(
    val usbDevice: UsbDevice,
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface,
    private val bulkIn: UsbEndpoint,
    private val bulkOut: UsbEndpoint,
    private val lun: Byte,
    override val blockSize: Int,
    override val totalBlocks: Long
) : BlockDevice {

    private val lock = Any()
    private val tagGenerator = AtomicInteger(1)
    private val chunkSize = 32768 // 32 KiB read-ahead chunks (compatible with strict USB bridges)
    private val chunkCache = object : LruCache<Long, ByteArray>(192) {} // ~6 MiB cache
    @Volatile
    private var closed = false
    override val isWritable: Boolean = true

    override fun readAt(byteOffset: Long, dst: ByteArray, dstOffset: Int, length: Int): Int {
        if (closed) throw IOException("USB disk bağlantısı kapatıldı.")
        if (byteOffset < 0L || byteOffset >= sizeBytes) return -1
        if (length <= 0) return 0

        val totalToRead = minOf(length.toLong(), sizeBytes - byteOffset).toInt()
        var copied = 0
        var pos = byteOffset

        while (copied < totalToRead) {
            val chunkIndex = pos / chunkSize
            val chunkStart = chunkIndex * chunkSize
            val offsetInChunk = (pos - chunkStart).toInt()
            val chunk = getOrReadChunk(chunkIndex, chunkStart)
            val available = (chunk.size - offsetInChunk).coerceAtLeast(0)
            if (available == 0) break
            val take = minOf(available, totalToRead - copied)
            System.arraycopy(chunk, offsetInChunk, dst, dstOffset + copied, take)
            copied += take
            pos += take
        }
        return copied
    }

    private fun getOrReadChunk(chunkIndex: Long, chunkStartByte: Long): ByteArray {
        chunkCache.get(chunkIndex)?.let { return it }
        synchronized(lock) {
            if (closed) throw IOException("USB disk bağlantısı kapatıldı.")
            chunkCache.get(chunkIndex)?.let { return it }

            val startLba = chunkStartByte / blockSize.toLong()
            val maxBlocks = ((sizeBytes - chunkStartByte) / blockSize.toLong()).coerceAtLeast(1L)
            val blocksPerChunk = (chunkSize / blockSize).coerceAtLeast(1)
            val count = minOf(blocksPerChunk.toLong(), maxBlocks).toInt()
            val data = readBlocksLocked(startLba, count)
            chunkCache.put(chunkIndex, data)
            return data
        }
    }

    private fun readBlocksLocked(startLba: Long, blockCount: Int): ByteArray {
        val totalBytes = blockCount * blockSize
        val useRead16 = startLba > 0xFFFFFFFFL || blockCount > 0xFFFF
        val cdb = if (useRead16) {
            ByteArray(16).apply {
                this[0] = 0x88.toByte() // SCSI READ(16)
                ByteBuffer.wrap(this, 2, 8).order(ByteOrder.BIG_ENDIAN).putLong(startLba)
                ByteBuffer.wrap(this, 10, 4).order(ByteOrder.BIG_ENDIAN).putInt(blockCount)
            }
        } else {
            ByteArray(10).apply {
                this[0] = 0x28.toByte() // SCSI READ(10)
                ByteBuffer.wrap(this, 2, 4).order(ByteOrder.BIG_ENDIAN).putInt(startLba.toInt())
                ByteBuffer.wrap(this, 7, 2).order(ByteOrder.BIG_ENDIAN).putShort(blockCount.toShort())
            }
        }
        return try {
            executeScsiRead(connection, bulkIn, bulkOut, tagGenerator, lun, cdb, totalBytes)
        } catch (firstErr: IOException) {
            // One-time stall recovery (clear endpoint halt + REQUEST SENSE + retry)
            clearEndpointHalt(connection, bulkIn)
            clearEndpointHalt(connection, bulkOut)
            val senseCdb = ByteArray(6).apply {
                this[0] = 0x03
                this[4] = 18
            }
            runCatching { executeScsiRead(connection, bulkIn, bulkOut, tagGenerator, lun, senseCdb, 18) }
            runCatching { Thread.sleep(50) }
            try {
                executeScsiRead(connection, bulkIn, bulkOut, tagGenerator, lun, cdb, totalBytes)
            } catch (_: IOException) {
                throw firstErr
            }
        }
    }

    override fun writeAt(byteOffset: Long, src: ByteArray, srcOffset: Int, length: Int) {
        if (length <= 0) return
        if (closed) throw IOException("USB disk bağlantısı kapatıldı.")
        if (byteOffset < 0L || byteOffset + length.toLong() > sizeBytes) {
            throw IOException("USB disk sınırları dışına yazma girişimi.")
        }

        synchronized(lock) {
            if (closed) throw IOException("USB disk bağlantısı kapatıldı.")
            val bs = blockSize.toLong()
            val firstLba = byteOffset / bs
            val lastLba = (byteOffset + length.toLong() - 1L) / bs
            val maxBlocksPerTransfer = (chunkSize / blockSize).coerceAtLeast(1)

            var curPos = byteOffset
            var remaining = length
            var curSrcOff = srcOffset

            while (remaining > 0) {
                val curLba = curPos / bs
                val offsetInSector = (curPos % bs).toInt()
                if (offsetInSector != 0 || remaining < blockSize) {
                    // Partial sector read-modify-write
                    val sectorData = readBlocksLocked(curLba, 1)
                    val take = minOf(blockSize - offsetInSector, remaining)
                    System.arraycopy(src, curSrcOff, sectorData, offsetInSector, take)
                    writeBlocksLocked(curLba, 1, sectorData, 0)
                    curPos += take
                    curSrcOff += take
                    remaining -= take
                } else {
                    // Sector-aligned bulk write (up to 32 KiB per SCSI WRITE command)
                    val fullBlocksAvail = remaining / blockSize
                    val blocksToWrite = minOf(fullBlocksAvail, maxBlocksPerTransfer)
                    val bytesToWrite = blocksToWrite * blockSize
                    writeBlocksLocked(curLba, blocksToWrite, src, curSrcOff)
                    curPos += bytesToWrite
                    curSrcOff += bytesToWrite
                    remaining -= bytesToWrite
                }
            }

            // Invalidate all read-cache chunks overlapping the written range
            val firstChunk = (firstLba * bs) / chunkSize.toLong()
            val lastChunk = ((lastLba + 1L) * bs - 1L) / chunkSize.toLong()
            for (c in firstChunk..lastChunk) {
                chunkCache.remove(c)
            }
        }
    }

    override fun flush() {
        synchronized(lock) {
            if (closed) return
            val syncCdb = ByteArray(10).apply { this[0] = 0x35 } // SCSI SYNCHRONIZE CACHE (10)
            runCatching {
                executeScsiNoData(connection, bulkIn, bulkOut, tagGenerator, lun, syncCdb)
            }
        }
    }

    private fun writeBlocksLocked(startLba: Long, blockCount: Int, data: ByteArray, dataOffset: Int) {
        val totalBytes = blockCount * blockSize
        val useWrite16 = startLba > 0xFFFFFFFFL || blockCount > 0xFFFF
        val cdb = if (useWrite16) {
            ByteArray(16).apply {
                this[0] = 0x8A.toByte() // SCSI WRITE(16)
                ByteBuffer.wrap(this, 2, 8).order(ByteOrder.BIG_ENDIAN).putLong(startLba)
                ByteBuffer.wrap(this, 10, 4).order(ByteOrder.BIG_ENDIAN).putInt(blockCount)
            }
        } else {
            ByteArray(10).apply {
                this[0] = 0x2A.toByte() // SCSI WRITE(10)
                ByteBuffer.wrap(this, 2, 4).order(ByteOrder.BIG_ENDIAN).putInt(startLba.toInt())
                ByteBuffer.wrap(this, 7, 2).order(ByteOrder.BIG_ENDIAN).putShort(blockCount.toShort())
            }
        }
        try {
            executeScsiWrite(connection, bulkIn, bulkOut, tagGenerator, lun, cdb, data, dataOffset, totalBytes)
        } catch (firstErr: IOException) {
            clearEndpointHalt(connection, bulkIn)
            clearEndpointHalt(connection, bulkOut)
            val senseCdb = ByteArray(6).apply {
                this[0] = 0x03
                this[4] = 18
            }
            runCatching { executeScsiRead(connection, bulkIn, bulkOut, tagGenerator, lun, senseCdb, 18) }
            runCatching { Thread.sleep(50) }
            try {
                executeScsiWrite(connection, bulkIn, bulkOut, tagGenerator, lun, cdb, data, dataOffset, totalBytes)
            } catch (_: IOException) {
                throw IOException("USB diske yazılamadı (yazma korumalı olabilir): ${firstErr.localizedMessage}", firstErr)
            }
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            chunkCache.evictAll()
            runCatching { connection.releaseInterface(usbInterface) }
            runCatching { connection.close() }
        }
    }

    companion object {
        private const val CBW_SIGNATURE = 0x43425355
        private const val CSW_SIGNATURE = 0x53425355
        private const val BOT_PROTOCOL = 0x50
        private const val SCSI_SUBCLASS = 0x06
        private const val TRANSFER_TIMEOUT_MS = 6000

        fun findMassStorageDevices(usbManager: UsbManager): List<UsbDevice> {
            return usbManager.deviceList.values.filter { findBotInterface(it) != null }
        }

        fun findBotInterface(device: UsbDevice): UsbInterface? {
            for (i in 0 until device.interfaceCount) {
                val iface = device.getInterface(i)
                if (iface.interfaceClass == UsbConstants.USB_CLASS_MASS_STORAGE &&
                    iface.interfaceSubclass == SCSI_SUBCLASS &&
                    iface.interfaceProtocol == BOT_PROTOCOL
                ) {
                    return iface
                }
            }
            // Fallback: any mass storage interface that exposes both a Bulk-IN and Bulk-OUT endpoint
            for (i in 0 until device.interfaceCount) {
                val iface = device.getInterface(i)
                if (iface.interfaceClass == UsbConstants.USB_CLASS_MASS_STORAGE &&
                    findBulkEndpoints(iface) != null
                ) {
                    return iface
                }
            }
            return null
        }

        private fun findBulkEndpoints(iface: UsbInterface): Pair<UsbEndpoint, UsbEndpoint>? {
            var epIn: UsbEndpoint? = null
            var epOut: UsbEndpoint? = null
            for (i in 0 until iface.endpointCount) {
                val ep = iface.getEndpoint(i)
                if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                    if (ep.direction == UsbConstants.USB_DIR_IN) epIn = ep
                    else if (ep.direction == UsbConstants.USB_DIR_OUT) epOut = ep
                }
            }
            return if (epIn != null && epOut != null) epIn to epOut else null
        }

        @Throws(IOException::class)
        fun open(usbManager: UsbManager, device: UsbDevice): UsbMassStorageBlockDevice {
            if (!usbManager.hasPermission(device)) {
                throw IOException("USB cihaz erişim izni verilmemiş.")
            }
            val iface = findBotInterface(device)
                ?: throw IOException("Bu USB cihazı Bulk-Only (BOT) depolama protokolünü desteklemiyor.")
            val (epIn, epOut) = findBulkEndpoints(iface)
                ?: throw IOException("USB depolama veri uç noktaları (Bulk IN/OUT) bulunamadı.")

            val conn = usbManager.openDevice(device)
                ?: throw IOException("USB cihazı açılamadı. Kabloyu kontrol edip tekrar deneyin.")

            if (!conn.claimInterface(iface, true)) {
                conn.close()
                throw IOException("USB depolama arayüzü kilitlenemedi (sistem veya başka bir uygulama kullanıyor olabilir).")
            }

            val tagGen = AtomicInteger(1)
            try {
                val maxLun = queryMaxLun(conn, iface)
                var lastError: Exception? = null

                for (lunInt in 0..maxLun) {
                    val candidateLun = lunInt.toByte()
                    try {
                        // Spin-up / Test Unit Ready retries (external HDDs/SSDs often return Unit Attention)
                        for (attempt in 0 until 8) {
                            try {
                                val turCdb = ByteArray(6) // 0x00 TEST UNIT READY
                                executeScsiNoData(conn, epIn, epOut, tagGen, candidateLun, turCdb)
                                break
                            } catch (_: IOException) {
                                val senseCdb = ByteArray(6).apply {
                                    this[0] = 0x03 // REQUEST SENSE
                                    this[4] = 18
                                }
                                runCatching { executeScsiRead(conn, epIn, epOut, tagGen, candidateLun, senseCdb, 18) }
                                if (attempt < 7) Thread.sleep(250)
                            }
                        }

                        var blockSize = 0
                        var totalBlocks = 0L
                        var needsCap16 = false

                        // READ CAPACITY (10)
                        try {
                            val cap10Cdb = ByteArray(10).apply { this[0] = 0x25 }
                            val cap10 = executeScsiRead(conn, epIn, epOut, tagGen, candidateLun, cap10Cdb, 8)
                            if (cap10.size >= 8) {
                                val bb10 = ByteBuffer.wrap(cap10).order(ByteOrder.BIG_ENDIAN)
                                val lastLba32 = bb10.int.toLong() and 0xFFFFFFFFL
                                blockSize = bb10.int
                                totalBlocks = lastLba32 + 1L
                                if (lastLba32 == 0xFFFFFFFFL || blockSize <= 0) {
                                    needsCap16 = true
                                }
                            } else {
                                needsCap16 = true
                            }
                        } catch (_: IOException) {
                            needsCap16 = true
                        }

                        // If > 2TB or READ CAPACITY(10) failed, query READ CAPACITY (16)
                        if (needsCap16) {
                            val cap16Cdb = ByteArray(16).apply {
                                this[0] = 0x9E.toByte()
                                this[1] = 0x10 // SERVICE ACTION: READ CAPACITY(16)
                                ByteBuffer.wrap(this, 10, 4).order(ByteOrder.BIG_ENDIAN).putInt(32)
                            }
                            val cap16 = executeScsiRead(conn, epIn, epOut, tagGen, candidateLun, cap16Cdb, 32)
                            if (cap16.size >= 12) {
                                val bb16 = ByteBuffer.wrap(cap16).order(ByteOrder.BIG_ENDIAN)
                                val lastLba64 = bb16.long
                                blockSize = bb16.int
                                totalBlocks = lastLba64 + 1L
                            }
                        }

                        if (blockSize in 512..65536 && totalBlocks > 0L) {
                            return UsbMassStorageBlockDevice(
                                usbDevice = device,
                                connection = conn,
                                usbInterface = iface,
                                bulkIn = epIn,
                                bulkOut = epOut,
                                lun = candidateLun,
                                blockSize = blockSize,
                                totalBlocks = totalBlocks
                            )
                        } else {
                            lastError = IOException("Geçersiz USB disk sektör boyutu ($blockSize) veya kapasitesi.")
                        }
                    } catch (e: Exception) {
                        lastError = e
                    }
                }

                throw lastError ?: IOException("USB disk kapasitesi okunamadı.")
            } catch (e: Exception) {
                runCatching { conn.releaseInterface(iface) }
                runCatching { conn.close() }
                if (e is IOException) throw e
                throw IOException("USB disk başlatılamadı: ${e.localizedMessage}", e)
            }
        }

        private fun queryMaxLun(conn: UsbDeviceConnection, iface: UsbInterface): Int {
            val buf = ByteArray(1)
            val n = runCatching {
                conn.controlTransfer(
                    0xA1, // DIR_IN | TYPE_CLASS | RECIP_INTERFACE
                    0xFE, // GET MAX LUN
                    0,
                    iface.id,
                    buf,
                    1,
                    2000
                )
            }.getOrDefault(-1)
            return if (n == 1) (buf[0].toInt() and 0xFF).coerceIn(0, 7) else 0
        }

        private fun buildCbw(tag: Int, transferLength: Int, flags: Byte, lun: Byte, cdb: ByteArray): ByteArray {
            val cbw = ByteArray(31)
            val bb = ByteBuffer.wrap(cbw).order(ByteOrder.LITTLE_ENDIAN)
            bb.putInt(CBW_SIGNATURE)
            bb.putInt(tag)
            bb.putInt(transferLength)
            cbw[12] = flags
            cbw[13] = (lun.toInt() and 0x0F).toByte()
            cbw[14] = cdb.size.toByte()
            System.arraycopy(cdb, 0, cbw, 15, cdb.size.coerceAtMost(16))
            return cbw
        }

        private fun executeScsiNoData(
            conn: UsbDeviceConnection,
            epIn: UsbEndpoint,
            epOut: UsbEndpoint,
            tagGen: AtomicInteger,
            lun: Byte,
            cdb: ByteArray
        ) {
            val tag = tagGen.getAndIncrement()
            val cbw = buildCbw(tag, 0, 0x00, lun, cdb)
            val sent = conn.bulkTransfer(epOut, cbw, cbw.size, TRANSFER_TIMEOUT_MS)
            if (sent != cbw.size) {
                clearEndpointHalt(conn, epOut)
                throw IOException("SCSI komutu gönderilemedi (sent=$sent)")
            }
            readAndVerifyCsw(conn, epIn, tag)
        }

        private fun executeScsiRead(
            conn: UsbDeviceConnection,
            epIn: UsbEndpoint,
            epOut: UsbEndpoint,
            tagGen: AtomicInteger,
            lun: Byte,
            cdb: ByteArray,
            expectedBytes: Int
        ): ByteArray {
            val tag = tagGen.getAndIncrement()
            val cbw = buildCbw(tag, expectedBytes, 0x80.toByte(), lun, cdb)
            val sent = conn.bulkTransfer(epOut, cbw, cbw.size, TRANSFER_TIMEOUT_MS)
            if (sent != cbw.size) {
                clearEndpointHalt(conn, epOut)
                throw IOException("SCSI okuma komutu gönderilemedi")
            }

            val data = ByteArray(expectedBytes)
            var received = 0
            while (received < expectedBytes) {
                val chunkLen = minOf(16384, expectedBytes - received)
                val tmp = ByteArray(chunkLen)
                val n = conn.bulkTransfer(epIn, tmp, chunkLen, TRANSFER_TIMEOUT_MS)
                if (n < 0) {
                    clearEndpointHalt(conn, epIn)
                    break
                }
                if (n == 0) break
                System.arraycopy(tmp, 0, data, received, n)
                received += n
            }

            readAndVerifyCsw(conn, epIn, tag)
            return if (received == expectedBytes) data else data.copyOf(received)
        }

        private fun executeScsiWrite(
            conn: UsbDeviceConnection,
            epIn: UsbEndpoint,
            epOut: UsbEndpoint,
            tagGen: AtomicInteger,
            lun: Byte,
            cdb: ByteArray,
            data: ByteArray,
            dataOffset: Int,
            length: Int
        ) {
            val tag = tagGen.getAndIncrement()
            val cbw = buildCbw(tag, length, 0x00, lun, cdb) // flags 0x00 = Host-to-Device (OUT)
            val sentCbw = conn.bulkTransfer(epOut, cbw, cbw.size, TRANSFER_TIMEOUT_MS)
            if (sentCbw != cbw.size) {
                clearEndpointHalt(conn, epOut)
                throw IOException("SCSI yazma komutu gönderilemedi (sent=$sentCbw)")
            }

            var written = 0
            while (written < length) {
                val chunkLen = minOf(16384, length - written)
                val slice = if (dataOffset + written == 0 && chunkLen == data.size) {
                    data
                } else {
                    data.copyOfRange(dataOffset + written, dataOffset + written + chunkLen)
                }
                val n = conn.bulkTransfer(epOut, slice, chunkLen, TRANSFER_TIMEOUT_MS)
                if (n <= 0) {
                    clearEndpointHalt(conn, epOut)
                    throw IOException("USB veri yazma aktarımı kesildi (n=$n)")
                }
                written += n
            }

            readAndVerifyCsw(conn, epIn, tag)
        }

        private fun readAndVerifyCsw(conn: UsbDeviceConnection, epIn: UsbEndpoint, expectedTag: Int) {
            val csw = ByteArray(13)
            var n = conn.bulkTransfer(epIn, csw, csw.size, TRANSFER_TIMEOUT_MS)
            if (n < 0) {
                clearEndpointHalt(conn, epIn)
                n = conn.bulkTransfer(epIn, csw, csw.size, TRANSFER_TIMEOUT_MS)
            }
            if (n != 13) throw IOException("USB CSW yanıtı okunamadı (len=$n)")
            val bb = ByteBuffer.wrap(csw).order(ByteOrder.LITTLE_ENDIAN)
            val sig = bb.int
            val tag = bb.int
            bb.int // residue
            val status = csw[12].toInt() and 0xFF
            if (sig != CSW_SIGNATURE || tag != expectedTag) {
                throw IOException("USB CSW imza/etiket uyuşmazlığı")
            }
            if (status != 0) {
                throw IOException("USB SCSI komutu hata döndürdü (status=$status)")
            }
        }

        private fun clearEndpointHalt(conn: UsbDeviceConnection, ep: UsbEndpoint) {
            runCatching {
                conn.controlTransfer(
                    0x02, // USB_RECIP_ENDPOINT
                    0x01, // CLEAR_FEATURE
                    0x00, // ENDPOINT_HALT
                    ep.address,
                    null,
                    0,
                    2000
                )
            }
        }
    }
}
