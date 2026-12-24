package com.example.data.sources.usb

import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * Pure-Kotlin Apple APFS Space Manager (`spaceman_phys_t` -> CAB -> CIB -> allocation bitmaps).
 *
 * Parses the latest container checkpoint (`NXSB` + `checkpoint_map_phys_t`) to locate the active
 * Space Manager object and safely allocates or frees physical container blocks while protecting
 * critical metadata regions (boot/checkpoint areas and keybags) and maintaining valid Fletcher-64
 * checksums on every modified block.
 */
internal class ApfsSpaceManager private constructor(
    private val device: BlockDevice,
    val blockSize: Int,
    val nxPaddr: Long,
    val nxXid: Long,
    val nxNextOid: Long,
    val nxOmapPaddr: Long,
    val nxOmapTreePaddr: Long,
    private val spacemanPaddr: Long,
    private val spacemanByteSize: Int,
    private var spacemanBytes: ByteArray,
    private val cibAddrs: List<Long>,
    private val protectedRanges: List<LongRange>
) {

    private data class CibRef(
        val cibPaddr: Long,
        val cibBytes: ByteArray,
        val chunkCount: Int
    )

    val totalFreeBlocks: Long
        get() = DiskCryptoEngine.readLeLong(spacemanBytes, SM_DEV_MAIN_OFFSET + 24)

    /**
     * Allocates [count] physical blocks (preferring contiguous runs) from initialized chunks,
     * marks them allocated (`1`) in their chunk bitmap blocks, updates `ci_free_count` and
     * `sm_dev[SD_MAIN].sm_free_count`, recomputes Fletcher-64 checksums, and writes to disk.
     */
    @Throws(IOException::class)
    fun allocateBlocks(count: Int, xid: Long = nxXid): List<LongRange> {
        if (count <= 0) return emptyList()
        if (!device.isWritable) throw IOException("APFS aygıtı salt okunurdur.")
        val result = mutableListOf<LongRange>()
        var remaining = count

        // Pass 1: allocate from chunks that already have a bitmap block (ci_bitmap_addr != 0)
        // Pass 2: if still needed, initialize an unallocated chunk's bitmap block inside itself
        for (pass in 0..1) {
            if (remaining <= 0) break
            for (cibPaddr in cibAddrs) {
                if (remaining <= 0) break
                val cib = readAndVerifyCib(cibPaddr) ?: continue
                var cibDirty = false

                for (ci in 0 until cib.chunkCount) {
                    if (remaining <= 0) break
                    val off = 40 + ci * 32
                    val chunkStart = DiskCryptoEngine.readLeLong(cib.cibBytes, off + 8)
                    val chunkBlocks = DiskCryptoEngine.readLeInt(cib.cibBytes, off + 16) and CI_COUNT_MASK
                    var chunkFree = DiskCryptoEngine.readLeInt(cib.cibBytes, off + 20) and CI_COUNT_MASK
                    var bitmapAddr = DiskCryptoEngine.readLeLong(cib.cibBytes, off + 24)
                    if (chunkBlocks <= 0 || chunkFree <= 0) continue

                    if (bitmapAddr == 0L) {
                        if (pass == 0) continue
                        // Initialize bitmap block in the first non-protected block of this chunk
                        val candidateBitmap = (0 until chunkBlocks).firstOrNull { bit ->
                            !isProtected(chunkStart + bit.toLong())
                        } ?: continue
                        bitmapAddr = chunkStart + candidateBitmap.toLong()
                        val freshBitmap = ByteArray(blockSize)
                        setBit(freshBitmap, candidateBitmap)
                        writeRawBlock(bitmapAddr, freshBitmap)
                        DiskCryptoEngine.writeLeLong(cib.cibBytes, off + 24, bitmapAddr)
                        chunkFree = (chunkFree - 1).coerceAtLeast(0)
                        DiskCryptoEngine.writeLeInt(cib.cibBytes, off + 20, chunkFree)
                        decrementSmFreeCount(1L)
                        cibDirty = true
                        if (chunkFree <= 0) continue
                    }

                    val bitmap = readRawBlock(bitmapAddr)
                    var bitmapDirty = false
                    var runStart = -1L
                    var runLen = 0
                    var bit = 0

                    while (bit < chunkBlocks && remaining > 0) {
                        val paddr = chunkStart + bit.toLong()
                        val isFree = !getBit(bitmap, bit) && !isProtected(paddr)
                        if (isFree) {
                            setBit(bitmap, bit)
                            bitmapDirty = true
                            remaining--
                            chunkFree = (chunkFree - 1).coerceAtLeast(0)
                            if (runStart < 0L) {
                                runStart = paddr
                                runLen = 1
                            } else if (paddr == runStart + runLen.toLong()) {
                                runLen++
                            } else {
                                result.add(runStart until (runStart + runLen.toLong()))
                                runStart = paddr
                                runLen = 1
                            }
                        } else if (runStart >= 0L) {
                            result.add(runStart until (runStart + runLen.toLong()))
                            runStart = -1L
                            runLen = 0
                        }
                        bit++
                    }
                    if (runStart >= 0L) {
                        result.add(runStart until (runStart + runLen.toLong()))
                    }

                    if (bitmapDirty) {
                        writeRawBlock(bitmapAddr, bitmap)
                        DiskCryptoEngine.writeLeLong(cib.cibBytes, off, xid)
                        DiskCryptoEngine.writeLeInt(cib.cibBytes, off + 20, chunkFree)
                        cibDirty = true
                    }
                }

                if (cibDirty) {
                    writeWithFletcher64(cibPaddr, cib.cibBytes)
                }
            }
        }

        val allocatedTotal = result.sumOf { (it.last - it.first + 1L) }
        if (allocatedTotal < count.toLong()) {
            // Roll back partial allocation so no blocks leak
            result.forEach { range ->
                runCatching { freeBlocks(range.first, range.last - range.first + 1L, xid) }
            }
            throw IOException("APFS diskinde yeterli boş alan kalmadı ($count blok gerekli).")
        }

        decrementSmFreeCount(allocatedTotal)
        writeSpaceman()
        return result
    }

    /**
     * Convenience wrapper allocating a single physical block.
     */
    @Throws(IOException::class)
    fun allocateSingleBlock(xid: Long = nxXid): Long {
        return allocateBlocks(1, xid).first().first
    }

    /**
     * Frees [blockCount] contiguous physical blocks starting at [startPaddr] by clearing their
     * bits in the owning chunk bitmap(s) and updating CIB and Space Manager free counts.
     */
    @Throws(IOException::class)
    fun freeBlocks(startPaddr: Long, blockCount: Long, xid: Long = nxXid) {
        if (blockCount <= 0L || startPaddr <= 0L) return
        if (!device.isWritable) throw IOException("APFS aygıtı salt okunurdur.")

        var curPaddr = startPaddr
        var remaining = blockCount
        var totalFreed = 0L

        for (cibPaddr in cibAddrs) {
            if (remaining <= 0L) break
            val cib = readAndVerifyCib(cibPaddr) ?: continue
            var cibDirty = false

            for (ci in 0 until cib.chunkCount) {
                if (remaining <= 0L) break
                val off = 40 + ci * 32
                val chunkStart = DiskCryptoEngine.readLeLong(cib.cibBytes, off + 8)
                val chunkBlocks = DiskCryptoEngine.readLeInt(cib.cibBytes, off + 16) and CI_COUNT_MASK
                val chunkEnd = chunkStart + chunkBlocks.toLong()
                if (curPaddr >= chunkEnd || curPaddr + remaining <= chunkStart) continue

                val bitmapAddr = DiskCryptoEngine.readLeLong(cib.cibBytes, off + 24)
                val overlapStart = maxOf(curPaddr, chunkStart)
                val overlapEnd = minOf(curPaddr + remaining, chunkEnd)
                val overlapCount = (overlapEnd - overlapStart).toInt()
                if (bitmapAddr == 0L) {
                    curPaddr = overlapEnd
                    remaining -= overlapCount.toLong()
                    continue
                }

                val bitmap = readRawBlock(bitmapAddr)
                var freedHere = 0
                for (k in 0 until overlapCount) {
                    val paddr = overlapStart + k.toLong()
                    if (isProtected(paddr)) continue
                    val bitIdx = (paddr - chunkStart).toInt()
                    if (getBit(bitmap, bitIdx)) {
                        clearBit(bitmap, bitIdx)
                        freedHere++
                    }
                }

                if (freedHere > 0) {
                    writeRawBlock(bitmapAddr, bitmap)
                    val oldFree = DiskCryptoEngine.readLeInt(cib.cibBytes, off + 20) and CI_COUNT_MASK
                    val newFree = (oldFree + freedHere).coerceAtMost(chunkBlocks)
                    DiskCryptoEngine.writeLeLong(cib.cibBytes, off, xid)
                    DiskCryptoEngine.writeLeInt(cib.cibBytes, off + 20, newFree)
                    cibDirty = true
                    totalFreed += freedHere.toLong()
                }
                curPaddr = overlapEnd
                remaining -= overlapCount.toLong()
            }

            if (cibDirty) {
                writeWithFletcher64(cibPaddr, cib.cibBytes)
            }
        }

        if (totalFreed > 0L) {
            incrementSmFreeCount(totalFreed)
            writeSpaceman()
        }
    }

    private fun decrementSmFreeCount(delta: Long) {
        val current = DiskCryptoEngine.readLeLong(spacemanBytes, SM_DEV_MAIN_OFFSET + 24)
        DiskCryptoEngine.writeLeLong(spacemanBytes, SM_DEV_MAIN_OFFSET + 24, (current - delta).coerceAtLeast(0L))
    }

    private fun incrementSmFreeCount(delta: Long) {
        val total = DiskCryptoEngine.readLeLong(spacemanBytes, SM_DEV_MAIN_OFFSET)
        val current = DiskCryptoEngine.readLeLong(spacemanBytes, SM_DEV_MAIN_OFFSET + 24)
        DiskCryptoEngine.writeLeLong(spacemanBytes, SM_DEV_MAIN_OFFSET + 24, (current + delta).coerceAtMost(total))
    }

    private fun writeSpaceman() {
        writeWithFletcher64(spacemanPaddr, spacemanBytes)
    }

    private fun isProtected(paddr: Long): Boolean {
        if (paddr <= 1L) return true
        return protectedRanges.any { paddr in it }
    }

    private fun readAndVerifyCib(cibPaddr: Long): CibRef? {
        val bytes = runCatching { readRawBlock(cibPaddr) }.getOrNull() ?: return null
        if (!DiskCryptoEngine.verifyApfsFletcher64(bytes)) return null
        val objType = DiskCryptoEngine.readLeInt(bytes, 24) and 0xFFFF
        if (objType != OBJECT_TYPE_SPACEMAN_CIB) return null
        val count = DiskCryptoEngine.readLeInt(bytes, 36).coerceIn(0, (blockSize - 40) / 32)
        return CibRef(cibPaddr, bytes, count)
    }

    private fun readRawBlock(paddr: Long): ByteArray {
        return device.readExact(paddr * blockSize.toLong(), blockSize)
    }

    private fun writeRawBlock(paddr: Long, data: ByteArray) {
        device.writeExact(paddr * blockSize.toLong(), data)
    }

    private fun writeWithFletcher64(paddr: Long, data: ByteArray) {
        val cksum = DiskCryptoEngine.computeApfsFletcher64(data)
        DiskCryptoEngine.writeLeLong(data, 0, cksum)
        device.writeExact(paddr * blockSize.toLong(), data)
    }

    private fun getBit(bitmap: ByteArray, bitIdx: Int): Boolean {
        val byteIdx = bitIdx ushr 3
        if (byteIdx !in bitmap.indices) return true
        return ((bitmap[byteIdx].toInt() ushr (bitIdx and 7)) and 1) != 0
    }

    private fun setBit(bitmap: ByteArray, bitIdx: Int) {
        val byteIdx = bitIdx ushr 3
        if (byteIdx in bitmap.indices) {
            bitmap[byteIdx] = (bitmap[byteIdx].toInt() or (1 shl (bitIdx and 7))).toByte()
        }
    }

    private fun clearBit(bitmap: ByteArray, bitIdx: Int) {
        val byteIdx = bitIdx ushr 3
        if (byteIdx in bitmap.indices) {
            bitmap[byteIdx] = (bitmap[byteIdx].toInt() and (1 shl (bitIdx and 7)).inv()).toByte()
        }
    }

    companion object {
        private const val OBJECT_TYPE_SPACEMAN = 0x0005
        private const val OBJECT_TYPE_SPACEMAN_CAB = 0x0006
        private const val OBJECT_TYPE_SPACEMAN_CIB = 0x0007
        private const val OBJECT_TYPE_CHECKPOINT_MAP = 0x000C
        private const val SM_DEV_MAIN_OFFSET = 48
        private const val CI_COUNT_MASK = 0x000FFFFF

        /**
         * Opens the active APFS Space Manager from the container's latest checkpoint.
         * Returns `null` if the container is Fusion, non-contiguous checkpoint area, or
         * Space Manager structures cannot be verified with Fletcher-64 (causing safe read-only mode).
         */
        fun open(
            device: BlockDevice,
            extraProtectedRanges: List<LongRange> = emptyList()
        ): ApfsSpaceManager? {
            if (!device.isWritable) return null
            val block0 = runCatching { device.readExact(0L, 4096) }.getOrNull() ?: return null
            if (block0.size < 1344 || String(block0, 32, 4, StandardCharsets.US_ASCII) != "NXSB") return null
            val blockSize = DiskCryptoEngine.readLeInt(block0, 36).takeIf { it in 4096..65536 } ?: 4096

            var bestBlock = if (blockSize == 4096) block0 else device.readExact(0L, blockSize)
            var bestPaddr = 0L
            var bestXid = DiskCryptoEngine.readLeLong(bestBlock, 16)

            val xpDescBlocksRaw = DiskCryptoEngine.readLeInt(bestBlock, 104)
            val xpDataBlocksRaw = DiskCryptoEngine.readLeInt(bestBlock, 108)
            val xpDescBase = DiskCryptoEngine.readLeLong(bestBlock, 112)
            val xpDataBase = DiskCryptoEngine.readLeLong(bestBlock, 120)

            // Reject non-contiguous checkpoint trees (bit 31 set)
            if ((xpDescBlocksRaw and Int.MIN_VALUE) != 0 || (xpDataBlocksRaw and Int.MIN_VALUE) != 0) {
                return null
            }
            val xpDescBlocks = xpDescBlocksRaw
            val xpDataBlocks = xpDataBlocksRaw
            if (xpDescBlocks <= 0 || xpDescBase <= 0L) return null

            // Scan checkpoint descriptor area for latest valid NXSB
            val cpmByXid = mutableMapOf<Long, MutableList<ByteArray>>()
            for (i in 0 until minOf(xpDescBlocks, 2048)) {
                val paddr = xpDescBase + i.toLong()
                val blk = runCatching { device.readExact(paddr * blockSize.toLong(), blockSize) }.getOrNull()
                    ?: continue
                if (!DiskCryptoEngine.verifyApfsFletcher64(blk)) continue
                val xid = DiskCryptoEngine.readLeLong(blk, 16)
                val objType = DiskCryptoEngine.readLeInt(blk, 24) and 0xFFFF
                if (String(blk, 32, 4, StandardCharsets.US_ASCII) == "NXSB") {
                    if (xid >= bestXid) {
                        bestXid = xid
                        bestPaddr = paddr
                        bestBlock = blk
                    }
                } else if (objType == OBJECT_TYPE_CHECKPOINT_MAP) {
                    cpmByXid.getOrPut(xid) { mutableListOf() }.add(blk)
                }
            }

            // Also directly inspect the winning checkpoint's exact ring-buffer range (nx_xp_desc_index..+len)
            val bestDescIndex = DiskCryptoEngine.readLeInt(bestBlock, 136)
            val bestDescLen = DiskCryptoEngine.readLeInt(bestBlock, 140)
            if (bestDescLen in 1..64 && xpDescBlocks > 0) {
                for (j in 0 until bestDescLen) {
                    val slot = ((bestDescIndex.toLong() + j.toLong()) % xpDescBlocks.toLong()).toInt()
                    if (slot < 0) continue
                    val paddr = xpDescBase + slot.toLong()
                    val blk = runCatching { device.readExact(paddr * blockSize.toLong(), blockSize) }.getOrNull()
                        ?: continue
                    if (!DiskCryptoEngine.verifyApfsFletcher64(blk)) continue
                    val objType = DiskCryptoEngine.readLeInt(blk, 24) and 0xFFFF
                    if (objType == OBJECT_TYPE_CHECKPOINT_MAP) {
                        val xid = DiskCryptoEngine.readLeLong(blk, 16)
                        cpmByXid.getOrPut(xid) { mutableListOf() }.add(blk)
                    }
                }
            }

            // Refuse Fusion containers (non-zero nx_fusion_uuid at offset 1328..1343)
            if (bestBlock.size >= 1344) {
                val hasFusion = (1328 until 1344).any { bestBlock[it] != 0.toByte() }
                if (hasFusion) return null
            }

            val nxNextOid = DiskCryptoEngine.readLeLong(bestBlock, 88)
            val spacemanOid = DiskCryptoEngine.readLeLong(bestBlock, 152)
            val nxOmapPaddr = DiskCryptoEngine.readLeLong(bestBlock, 160)
            val nxOmapBlock = runCatching { device.readExact(nxOmapPaddr * blockSize.toLong(), blockSize) }.getOrNull()
                ?: return null
            if (!DiskCryptoEngine.verifyApfsFletcher64(nxOmapBlock)) return null
            val nxOmapTreePaddr = DiskCryptoEngine.readLeLong(nxOmapBlock, 48)

            // Resolve spacemanOid -> physical address via checkpoint_map_phys_t matching bestXid
            var spacemanPaddr = 0L
            var spacemanSize = blockSize
            val maps = cpmByXid[bestXid].orEmpty()
            for (cpm in maps) {
                val cpmCount = DiskCryptoEngine.readLeInt(cpm, 36).coerceIn(0, (blockSize - 40) / 40)
                for (m in 0 until cpmCount) {
                    val mOff = 40 + m * 40
                    val oid = DiskCryptoEngine.readLeLong(cpm, mOff + 24)
                    if (oid == spacemanOid) {
                        spacemanSize = DiskCryptoEngine.readLeInt(cpm, mOff + 8).coerceAtLeast(blockSize)
                        spacemanPaddr = DiskCryptoEngine.readLeLong(cpm, mOff + 32)
                        break
                    }
                }
                if (spacemanPaddr > 0L) break
            }
            if (spacemanPaddr <= 0L) return null

            val smBytes = runCatching { device.readExact(spacemanPaddr * blockSize.toLong(), spacemanSize) }.getOrNull()
                ?: return null
            if (!DiskCryptoEngine.verifyApfsFletcher64(smBytes)) return null
            val smType = DiskCryptoEngine.readLeInt(smBytes, 24) and 0xFFFF
            if (smType != OBJECT_TYPE_SPACEMAN) return null

            // Parse SD_MAIN CIB/CAB addresses
            val cibCount = DiskCryptoEngine.readLeInt(smBytes, SM_DEV_MAIN_OFFSET + 16)
            val cabCount = DiskCryptoEngine.readLeInt(smBytes, SM_DEV_MAIN_OFFSET + 20)
            val addrOffset = DiskCryptoEngine.readLeInt(smBytes, SM_DEV_MAIN_OFFSET + 32)
            if (addrOffset < 144 || addrOffset >= smBytes.size) return null

            val cibAddrs = mutableListOf<Long>()
            val protectedRanges = mutableListOf<LongRange>()
            protectedRanges.add(0L..1L)
            protectedRanges.add(xpDescBase until (xpDescBase + xpDescBlocks.toLong()))
            if (xpDataBase > 0L && xpDataBlocks > 0) {
                protectedRanges.add(xpDataBase until (xpDataBase + xpDataBlocks.toLong()))
            }
            val keylockerStart = DiskCryptoEngine.readLeLong(bestBlock, 1296)
            val keylockerCount = DiskCryptoEngine.readLeLong(bestBlock, 1304)
            if (keylockerStart > 0L && keylockerCount > 0L) {
                protectedRanges.add(keylockerStart until (keylockerStart + keylockerCount))
            }
            protectedRanges.add(nxOmapPaddr..nxOmapPaddr)
            protectedRanges.add(nxOmapTreePaddr..nxOmapTreePaddr)
            protectedRanges.addAll(extraProtectedRanges)

            if (cabCount == 0) {
                for (i in 0 until cibCount) {
                    val off = addrOffset + i * 8
                    if (off + 8 > smBytes.size) break
                    val addr = DiskCryptoEngine.readLeLong(smBytes, off)
                    if (addr > 0L) {
                        cibAddrs.add(addr)
                        protectedRanges.add(addr..addr)
                    }
                }
            } else {
                for (c in 0 until cabCount) {
                    val off = addrOffset + c * 8
                    if (off + 8 > smBytes.size) break
                    val cabAddr = DiskCryptoEngine.readLeLong(smBytes, off)
                    if (cabAddr <= 0L) continue
                    protectedRanges.add(cabAddr..cabAddr)
                    val cabBytes = runCatching { device.readExact(cabAddr * blockSize.toLong(), blockSize) }.getOrNull()
                        ?: continue
                    if (!DiskCryptoEngine.verifyApfsFletcher64(cabBytes)) continue
                    val cabType = DiskCryptoEngine.readLeInt(cabBytes, 24) and 0xFFFF
                    if (cabType != OBJECT_TYPE_SPACEMAN_CAB) continue
                    val countInCab = DiskCryptoEngine.readLeInt(cabBytes, 36).coerceIn(0, (blockSize - 40) / 8)
                    for (j in 0 until countInCab) {
                        val cibAddr = DiskCryptoEngine.readLeLong(cabBytes, 40 + j * 8)
                        if (cibAddr > 0L) {
                            cibAddrs.add(cibAddr)
                            protectedRanges.add(cibAddr..cibAddr)
                        }
                    }
                }
            }

            if (cibAddrs.isEmpty()) return null

            return ApfsSpaceManager(
                device = device,
                blockSize = blockSize,
                nxPaddr = bestPaddr,
                nxXid = bestXid,
                nxNextOid = nxNextOid,
                nxOmapPaddr = nxOmapPaddr,
                nxOmapTreePaddr = nxOmapTreePaddr,
                spacemanPaddr = spacemanPaddr,
                spacemanByteSize = spacemanSize,
                spacemanBytes = smBytes,
                cibAddrs = cibAddrs,
                protectedRanges = protectedRanges
            )
        }
    }
}
