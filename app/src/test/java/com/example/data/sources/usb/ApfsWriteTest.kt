package com.example.data.sources.usb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets

class ApfsWriteTest {

    private class InMemoryBlockDevice(
        val data: ByteArray,
        override val blockSize: Int = 4096,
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
                throw IOException("Write out of bounds")
            }
            System.arraycopy(src, srcOffset, data, byteOffset.toInt(), length)
        }

        override fun flush() {
            flushCount++
        }

        override fun close() = Unit
    }

    /**
     * Builds a synthetic, fully spec-compliant APFS container (128 x 4096B blocks) with:
     * - Block 0: NXSB (backup superblock)
     * - Block 1: checkpoint_map_phys_t (mapping spaceman OID 100 -> paddr 3)
     * - Block 2: NXSB (latest checkpoint in xp_desc_base=1, xp_desc_blocks=2)
     * - Block 3: spaceman_phys_t (in xp_data_base=3, xp_data_blocks=2) pointing to CIB at block 5
     * - Block 5: chunk_info_block_t (single chunk: blocks 0..127, bitmap at block 6)
     * - Block 6: chunk allocation bitmap (blocks 0..15 allocated, blocks 16..127 free!)
     * - Block 7: Container OMAP (omap_phys_t) -> tree at block 8
     * - Block 8: Container OMAP B-tree leaf (maps fsOid=1024 -> apsbPaddr=9)
     * - Block 9: APSB (volume superblock; optional snapshots, optional encryption)
     * - Block 10: Volume OMAP (omap_phys_t) -> tree at block 11
     * - Block 11: Volume OMAP B-tree leaf (maps fsRootTreeOid=2048 -> paddr 12)
     * - Block 12: FS Root B-tree root leaf (contains root directory inode 2; encrypted if isEncrypted)
     * - Block 13: apfs_extentref_tree root leaf (empty physical B-tree)
     * - Block 14: Container Keybag (if isEncrypted, encrypted with nxUuid)
     * - Block 15: Volume Keybag (if isEncrypted, encrypted with volUuid)
     */
    private fun createSyntheticApfsContainer(
        isEncrypted: Boolean,
        password: String = "TestApfsPass123!",
        numSnapshots: Long = 0L
    ): InMemoryBlockDevice {
        val bs = 4096
        val totalBlocks = 128
        val img = ByteArray(totalBlocks * bs)
        val xid = 10L
        val nxUuid = ByteArray(16) { (0x10 + it).toByte() }
        val volUuid = ByteArray(16) { (0xA0 + it).toByte() }
        val vek = ByteArray(32) { (0x30 + it * 3).toByte() }
        val vekK1 = vek.copyOfRange(0, 16)
        val vekK2 = vek.copyOfRange(16, 32)

        fun writeBlock(paddr: Int, blk: ByteArray, fletcher: Boolean = true) {
            if (fletcher) {
                DiskCryptoEngine.writeLeLong(blk, 0, DiskCryptoEngine.computeApfsFletcher64(blk))
            }
            System.arraycopy(blk, 0, img, paddr * bs, bs)
        }

        fun encryptBlockXts(plain: ByteArray, paddr: Long, k1: ByteArray, k2: ByteArray): ByteArray {
            val out = ByteArray(bs)
            val units = bs / 512
            for (s in 0 until units) {
                val enc = DiskCryptoEngine.aesXtsEncryptUnit(
                    k1, k2, tweakValue = paddr * units + s,
                    plaintext = plain.copyOfRange(s * 512, (s + 1) * 512)
                )
                System.arraycopy(enc, 0, out, s * 512, 512)
            }
            return out
        }

        // 1. NXSB helper
        fun buildNxsb(): ByteArray {
            val b = ByteArray(bs)
            DiskCryptoEngine.writeLeLong(b, 8, 1L) // o_oid
            DiskCryptoEngine.writeLeLong(b, 16, xid) // o_xid
            DiskCryptoEngine.writeLeInt(b, 24, 0x80000001.toInt()) // ephemeral NXSB
            System.arraycopy("NXSB".toByteArray(StandardCharsets.US_ASCII), 0, b, 32, 4)
            DiskCryptoEngine.writeLeInt(b, 36, bs)
            DiskCryptoEngine.writeLeLong(b, 40, totalBlocks.toLong())
            System.arraycopy(nxUuid, 0, b, 72, 16)
            DiskCryptoEngine.writeLeLong(b, 88, 5000L) // nx_next_oid
            DiskCryptoEngine.writeLeLong(b, 96, xid + 1L) // nx_next_xid
            DiskCryptoEngine.writeLeInt(b, 104, 2) // nx_xp_desc_blocks
            DiskCryptoEngine.writeLeInt(b, 108, 2) // nx_xp_data_blocks
            DiskCryptoEngine.writeLeLong(b, 112, 1L) // nx_xp_desc_base
            DiskCryptoEngine.writeLeLong(b, 120, 3L) // nx_xp_data_base
            DiskCryptoEngine.writeLeInt(b, 136, 0) // nx_xp_desc_index
            DiskCryptoEngine.writeLeInt(b, 140, 2) // nx_xp_desc_len
            DiskCryptoEngine.writeLeLong(b, 152, 100L) // nx_spaceman_oid
            DiskCryptoEngine.writeLeLong(b, 160, 7L) // nx_omap_oid
            DiskCryptoEngine.writeLeLong(b, 184, 1024L) // nx_fs_oid[0]
            if (isEncrypted) {
                DiskCryptoEngine.writeLeLong(b, 1296, 14L) // nx_keylocker.pr_start_paddr
                DiskCryptoEngine.writeLeLong(b, 1304, 1L)  // nx_keylocker.pr_block_count
            }
            return b
        }
        writeBlock(0, buildNxsb())
        writeBlock(2, buildNxsb())

        // 2. Block 1: checkpoint_map_phys_t mapping spaceman OID 100 -> paddr 3
        val cpm = ByteArray(bs)
        DiskCryptoEngine.writeLeLong(cpm, 8, 1L)
        DiskCryptoEngine.writeLeLong(cpm, 16, xid)
        DiskCryptoEngine.writeLeInt(cpm, 24, 0x4000000C) // PHYSICAL | CHECKPOINT_MAP
        DiskCryptoEngine.writeLeInt(cpm, 32, 1) // CHECKPOINT_MAP_LAST
        DiskCryptoEngine.writeLeInt(cpm, 36, 1) // cpm_count = 1
        DiskCryptoEngine.writeLeInt(cpm, 40 + 0, 0x80000005.toInt()) // SPACEMAN
        DiskCryptoEngine.writeLeInt(cpm, 40 + 8, bs) // cpm_size
        DiskCryptoEngine.writeLeLong(cpm, 40 + 24, 100L) // cpm_oid
        DiskCryptoEngine.writeLeLong(cpm, 40 + 32, 3L) // cpm_paddr
        writeBlock(1, cpm)

        // 3. Block 3: spaceman_phys_t
        val sm = ByteArray(bs)
        DiskCryptoEngine.writeLeLong(sm, 8, 100L)
        DiskCryptoEngine.writeLeLong(sm, 16, xid)
        DiskCryptoEngine.writeLeInt(sm, 24, 0x80000005.toInt()) // EPHEMERAL | SPACEMAN
        DiskCryptoEngine.writeLeInt(sm, 32, bs) // sm_block_size
        DiskCryptoEngine.writeLeInt(sm, 36, totalBlocks) // sm_blocks_per_chunk
        DiskCryptoEngine.writeLeInt(sm, 40, 1) // sm_chunks_per_cib
        DiskCryptoEngine.writeLeInt(sm, 44, 1) // sm_cibs_per_cab
        // sm_dev[SD_MAIN] at offset 48
        DiskCryptoEngine.writeLeLong(sm, 48 + 0, totalBlocks.toLong()) // sm_block_count
        DiskCryptoEngine.writeLeLong(sm, 48 + 8, 1L) // sm_chunk_count
        DiskCryptoEngine.writeLeInt(sm, 48 + 16, 1) // sm_cib_count
        DiskCryptoEngine.writeLeInt(sm, 48 + 20, 0) // sm_cab_count
        DiskCryptoEngine.writeLeLong(sm, 48 + 24, (totalBlocks - 16).toLong()) // sm_free_count
        DiskCryptoEngine.writeLeInt(sm, 48 + 32, 256) // sm_addr_offset
        DiskCryptoEngine.writeLeLong(sm, 256, 5L) // CIB paddr = 5
        writeBlock(3, sm)

        // 4. Block 5: chunk_info_block_t
        val cib = ByteArray(bs)
        DiskCryptoEngine.writeLeLong(cib, 8, 5L)
        DiskCryptoEngine.writeLeLong(cib, 16, xid)
        DiskCryptoEngine.writeLeInt(cib, 24, 0x40000007) // PHYSICAL | SPACEMAN_CIB
        DiskCryptoEngine.writeLeInt(cib, 32, 0) // cib_index
        DiskCryptoEngine.writeLeInt(cib, 36, 1) // cib_chunk_info_count
        DiskCryptoEngine.writeLeLong(cib, 40 + 0, xid) // ci_xid
        DiskCryptoEngine.writeLeLong(cib, 40 + 8, 0L) // ci_addr
        DiskCryptoEngine.writeLeInt(cib, 40 + 16, totalBlocks) // ci_block_count
        DiskCryptoEngine.writeLeInt(cib, 40 + 20, totalBlocks - 16) // ci_free_count
        DiskCryptoEngine.writeLeLong(cib, 40 + 24, 6L) // ci_bitmap_addr = 6
        writeBlock(5, cib)

        // 5. Block 6: allocation bitmap (bits 0..15 set -> 0xFF, 0xFF)
        val bm = ByteArray(bs)
        bm[0] = 0xFF.toByte()
        bm[1] = 0xFF.toByte()
        writeBlock(6, bm, fletcher = false)

        // 6. Block 7 & 8: Container OMAP (maps fsOid 1024 -> paddr 9)
        val cOmap = ByteArray(bs)
        DiskCryptoEngine.writeLeLong(cOmap, 8, 7L)
        DiskCryptoEngine.writeLeLong(cOmap, 16, xid)
        DiskCryptoEngine.writeLeInt(cOmap, 24, 0x4000000B)
        DiskCryptoEngine.writeLeLong(cOmap, 48, 8L) // om_tree_oid = 8
        writeBlock(7, cOmap)

        val cOmapTree = buildFixedOmapLeaf(
            bs = bs, oid = 8L, xid = xid,
            entries = listOf(1024L to 9L)
        )
        writeBlock(8, cOmapTree)

        // 7. Block 9: APSB
        val apsb = ByteArray(bs)
        DiskCryptoEngine.writeLeLong(apsb, 8, 1024L)
        DiskCryptoEngine.writeLeLong(apsb, 16, xid)
        DiskCryptoEngine.writeLeInt(apsb, 24, 0x0000000D) // VIRTUAL | FS
        System.arraycopy("APSB".toByteArray(StandardCharsets.US_ASCII), 0, apsb, 32, 4)
        DiskCryptoEngine.writeLeLong(apsb, 56, 0x09L) // CASE_INSENSITIVE | NORMALIZATION_INSENSITIVE
        DiskCryptoEngine.writeLeLong(apsb, 120, 4L) // apfs_fs_alloc_count
        DiskCryptoEngine.writeLeLong(apsb, 128, 10L) // apfs_omap_oid = 10
        DiskCryptoEngine.writeLeLong(apsb, 136, 2048L) // apfs_root_tree_oid = 2048
        DiskCryptoEngine.writeLeLong(apsb, 144, 13L) // apfs_extentref_tree_oid = 13
        DiskCryptoEngine.writeLeLong(apsb, 176, 16L) // apfs_next_obj_id = 16
        DiskCryptoEngine.writeLeLong(apsb, 184, 0L) // apfs_num_files
        DiskCryptoEngine.writeLeLong(apsb, 192, 1L) // apfs_num_directories (root)
        DiskCryptoEngine.writeLeLong(apsb, 216, numSnapshots) // apfs_num_snapshots
        System.arraycopy(volUuid, 0, apsb, 240, 16)
        val fsFlags = if (isEncrypted) 0x08L else 0x01L // APFS_FS_ONEKEY vs APFS_FS_UNENCRYPTED
        DiskCryptoEngine.writeLeLong(apsb, 264, fsFlags)
        val volName = if (isEncrypted) "EncryptedAPFS" else "PlainAPFS"
        System.arraycopy(volName.toByteArray(StandardCharsets.UTF_8), 0, apsb, 704, volName.length)
        writeBlock(9, apsb)

        // 8. Block 10 & 11: Volume OMAP (maps fsRootTreeOid 2048 -> paddr 12)
        val vOmap = ByteArray(bs)
        DiskCryptoEngine.writeLeLong(vOmap, 8, 10L)
        DiskCryptoEngine.writeLeLong(vOmap, 16, xid)
        DiskCryptoEngine.writeLeInt(vOmap, 24, 0x4000000B)
        DiskCryptoEngine.writeLeLong(vOmap, 48, 11L) // om_tree_oid = 11
        writeBlock(10, vOmap)

        val vOmapTree = buildFixedOmapLeaf(
            bs = bs, oid = 11L, xid = xid,
            entries = listOf(2048L to 12L)
        )
        writeBlock(11, vOmapTree)

        // 9. Block 12: FS Root B-tree root leaf containing root directory inode (id=2)
        val rootInodeKey = ByteArray(8).also {
            DiskCryptoEngine.writeLeLong(it, 0, (3L shl 60) or 2L) // APFS_TYPE_INODE, oid=2
        }
        val rootInodeVal = ByteArray(92).also {
            DiskCryptoEngine.writeLeLong(it, 0x00, 1L) // parent_id = 1
            DiskCryptoEngine.writeLeLong(it, 0x08, 2L) // private_id = 2
            DiskCryptoEngine.writeLeInt(it, 0x38, 0)   // nchildren = 0
            DiskCryptoEngine.writeLeUShort(it, 0x50, 0x41ED) // S_IFDIR | 0755
        }
        val fsRootPlain = buildVariableRootLeaf(
            bs = bs, oid = 2048L, xid = xid,
            objType = 0x00000002, objSubtype = 0x0000000E,
            entries = listOf(rootInodeKey to rootInodeVal)
        )
        DiskCryptoEngine.writeLeLong(fsRootPlain, 0, DiskCryptoEngine.computeApfsFletcher64(fsRootPlain))
        if (isEncrypted) {
            writeBlock(12, encryptBlockXts(fsRootPlain, 12L, vekK1, vekK2), fletcher = false)
        } else {
            writeBlock(12, fsRootPlain, fletcher = false)
        }

        // 10. Block 13: ExtentRef Tree root leaf (empty variable-KV physical B-tree)
        val extRefPlain = buildVariableRootLeaf(
            bs = bs, oid = 13L, xid = xid,
            objType = 0x40000002, objSubtype = 0x0000000F,
            entries = emptyList()
        )
        writeBlock(13, extRefPlain)

        // 11. Blocks 14 & 15: Container Keybag + Volume Keybag (when encrypted)
        if (isEncrypted) {
            val salt = ByteArray(16) { (0x55 + it).toByte() }
            val iterations = 1000 // fast for unit tests
            val kek = ByteArray(32) { (0x70 + it).toByte() }
            val derived = DiskCryptoEngine.pbkdf2HmacSha256(password.toCharArray(), salt, iterations, 32)
            val wrappedKek = DiskCryptoEngine.aesKeyWrapRfc3394(derived, kek)
            val wrappedVek = DiskCryptoEngine.aesKeyWrapRfc3394(kek, vek)

            // Build DER for wrapped VEK (SEQUENCE { [3] wrappedVek })
            val vekDer = buildDerSequence(listOf(0x83 to wrappedVek))
            // Build DER for password KEK record (SEQUENCE { [3] wrappedKek, [4] iterations, [5] salt })
            val iterBytes = byteArrayOf(((iterations ushr 8) and 0xFF).toByte(), (iterations and 0xFF).toByte())
            val kekDer = buildDerSequence(listOf(0x83 to wrappedKek, 0x84 to iterBytes, 0x85 to salt))

            val volKbPrange = ByteArray(16).also {
                DiskCryptoEngine.writeLeLong(it, 0, 15L) // start = block 15
                DiskCryptoEngine.writeLeLong(it, 8, 1L)  // count = 1
            }

            // Container Keybag at block 14 (encrypted with nxUuid, nxUuid)
            val cKb = buildKeybagBlock(
                bs = bs,
                entries = listOf(
                    Triple(volUuid, 2, vekDer), // KB_TAG_VOLUME_KEY
                    Triple(volUuid, 3, volKbPrange) // KB_TAG_VOLUME_UNLOCK_RECORDS
                )
            )
            DiskCryptoEngine.writeLeLong(cKb, 0, DiskCryptoEngine.computeApfsFletcher64(cKb))
            writeBlock(14, encryptBlockXts(cKb, 14L, nxUuid, nxUuid), fletcher = false)

            // Volume Keybag at block 15 (encrypted with volUuid, volUuid)
            val vKb = buildKeybagBlock(
                bs = bs,
                entries = listOf(Triple(volUuid, 3, kekDer))
            )
            DiskCryptoEngine.writeLeLong(vKb, 0, DiskCryptoEngine.computeApfsFletcher64(vKb))
            writeBlock(15, encryptBlockXts(vKb, 15L, volUuid, volUuid), fletcher = false)
        }

        return InMemoryBlockDevice(img, blockSize = bs)
    }

    private fun buildFixedOmapLeaf(bs: Int, oid: Long, xid: Long, entries: List<Pair<Long, Long>>): ByteArray {
        val b = ByteArray(bs)
        DiskCryptoEngine.writeLeLong(b, 8, oid)
        DiskCryptoEngine.writeLeLong(b, 16, xid)
        DiskCryptoEngine.writeLeInt(b, 24, 0x40000002) // PHYSICAL | BTREE
        DiskCryptoEngine.writeLeInt(b, 28, 0x0000000B) // OMAP
        DiskCryptoEngine.writeLeUShort(b, 32, 0x0007) // ROOT | LEAF | FIXED_KV_SIZE
        DiskCryptoEngine.writeLeUShort(b, 34, 0) // level 0
        DiskCryptoEngine.writeLeInt(b, 36, entries.size)
        val tocLen = entries.size * 4
        DiskCryptoEngine.writeLeUShort(b, 40, 0)
        DiskCryptoEngine.writeLeUShort(b, 42, tocLen)
        val keyStart = 56 + tocLen
        val valEnd = bs - 40
        entries.forEachIndexed { idx, (targetOid, targetPaddr) ->
            val kOff = idx * 16
            val vOff = (idx + 1) * 16
            DiskCryptoEngine.writeLeUShort(b, 56 + idx * 4, kOff)
            DiskCryptoEngine.writeLeUShort(b, 56 + idx * 4 + 2, vOff)
            DiskCryptoEngine.writeLeLong(b, keyStart + kOff, targetOid)
            DiskCryptoEngine.writeLeLong(b, keyStart + kOff + 8, xid)
            DiskCryptoEngine.writeLeInt(b, valEnd - vOff, 0)
            DiskCryptoEngine.writeLeInt(b, valEnd - vOff + 4, bs)
            DiskCryptoEngine.writeLeLong(b, valEnd - vOff + 8, targetPaddr)
        }
        // btree_info_t at bs - 40
        val infoOff = bs - 40
        DiskCryptoEngine.writeLeInt(b, infoOff + 4, bs)
        DiskCryptoEngine.writeLeInt(b, infoOff + 8, 16) // bt_key_size
        DiskCryptoEngine.writeLeInt(b, infoOff + 12, 16) // bt_val_size
        DiskCryptoEngine.writeLeInt(b, infoOff + 16, 16)
        DiskCryptoEngine.writeLeInt(b, infoOff + 20, 16)
        DiskCryptoEngine.writeLeLong(b, infoOff + 24, entries.size.toLong())
        DiskCryptoEngine.writeLeLong(b, infoOff + 32, 1L)
        return b
    }

    private fun buildVariableRootLeaf(
        bs: Int,
        oid: Long,
        xid: Long,
        objType: Int,
        objSubtype: Int,
        entries: List<Pair<ByteArray, ByteArray>>
    ): ByteArray {
        val b = ByteArray(bs)
        DiskCryptoEngine.writeLeLong(b, 8, oid)
        DiskCryptoEngine.writeLeLong(b, 16, xid)
        DiskCryptoEngine.writeLeInt(b, 24, objType)
        DiskCryptoEngine.writeLeInt(b, 28, objSubtype)
        DiskCryptoEngine.writeLeUShort(b, 32, 0x0003) // ROOT | LEAF
        DiskCryptoEngine.writeLeUShort(b, 34, 0)
        DiskCryptoEngine.writeLeInt(b, 36, entries.size)
        val tocLen = entries.size * 8
        DiskCryptoEngine.writeLeUShort(b, 40, 0)
        DiskCryptoEngine.writeLeUShort(b, 42, tocLen)
        val keyStart = 56 + tocLen
        val valEnd = bs - 40
        var kCur = 0
        var vCur = 0
        entries.forEachIndexed { idx, (k, v) ->
            System.arraycopy(k, 0, b, keyStart + kCur, k.size)
            vCur += v.size
            System.arraycopy(v, 0, b, valEnd - vCur, v.size)
            val eOff = 56 + idx * 8
            DiskCryptoEngine.writeLeUShort(b, eOff, kCur)
            DiskCryptoEngine.writeLeUShort(b, eOff + 2, k.size)
            DiskCryptoEngine.writeLeUShort(b, eOff + 4, vCur)
            DiskCryptoEngine.writeLeUShort(b, eOff + 6, v.size)
            kCur += k.size
        }
        val infoOff = bs - 40
        DiskCryptoEngine.writeLeInt(b, infoOff + 4, bs)
        DiskCryptoEngine.writeLeLong(b, infoOff + 24, entries.size.toLong())
        DiskCryptoEngine.writeLeLong(b, infoOff + 32, 1L)
        return b
    }

    private fun buildKeybagBlock(bs: Int, entries: List<Triple<ByteArray, Int, ByteArray>>): ByteArray {
        val b = ByteArray(bs)
        DiskCryptoEngine.writeLeUShort(b, 32, 2) // kl_version = 2
        DiskCryptoEngine.writeLeUShort(b, 34, entries.size)
        var pos = 48
        for ((uuid, tag, payload) in entries) {
            System.arraycopy(uuid, 0, b, pos, 16)
            DiskCryptoEngine.writeLeUShort(b, pos + 16, tag)
            DiskCryptoEngine.writeLeUShort(b, pos + 18, payload.size)
            System.arraycopy(payload, 0, b, pos + 24, payload.size)
            pos = ((pos + 24 + payload.size + 15) / 16) * 16
        }
        return b
    }

    private fun buildDerSequence(items: List<Pair<Int, ByteArray>>): ByteArray {
        val inner = ByteArrayOutputStream()
        for ((tag, bytes) in items) {
            inner.write(tag)
            inner.write(bytes.size)
            inner.write(bytes)
        }
        val body = inner.toByteArray()
        return ByteArrayOutputStream().apply {
            write(0x30)
            write(body.size)
            write(body)
        }.toByteArray()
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
    fun apfsEncrypted_fullLifecycleCreateCutMoveRenameUpdateSplitAndDelete() {
        val dev = createSyntheticApfsContainer(isEncrypted = true, password = "MyMacUsbPassword!")
        val vol = ApfsEncryptedVolume.mountVolume(dev, 0, "MyMacUsbPassword!")
        assertTrue(vol.isWritable)
        assertEquals("EncryptedAPFS", vol.volumeName)
        assertTrue(vol.listDirectory(vol.rootDirectoryId).isEmpty())

        // 1. Create a multi-block encrypted file with Turkish Unicode filename
        val payload = ByteArray(10_000) { ((it * 19 + 5) and 0xFF).toByte() }
        val secretMarker = "GIZLI_APFS_METIN_2026".toByteArray(Charsets.UTF_8)
        System.arraycopy(secretMarker, 0, payload, 100, secretMarker.size)

        val file1 = vol.createFile(vol.rootDirectoryId, "Şifreli Belge 2026.pdf", payload)
        assertEquals("Şifreli Belge 2026.pdf", file1.name)
        assertArrayEquals(payload, readAll(vol, file1.id))

        // Confirm raw backing disk does NOT leak plaintext bytes!
        val rawLatin = String(dev.data, StandardCharsets.ISO_8859_1)
        assertFalse(rawLatin.contains("GIZLI_APFS_METIN_2026"))

        // 2. Create subfolder and CUT/MOVE file into subfolder (O(1) re-parent)
        val folder = vol.createDirectory(vol.rootDirectoryId, "Gizli Klasör")
        val moved = vol.moveEntry(vol.rootDirectoryId, file1.id, file1.name, folder.id)
        assertEquals(file1.id, moved.id)
        assertTrue(vol.listDirectory(vol.rootDirectoryId).none { it.name == "Şifreli Belge 2026.pdf" })
        assertEquals(1, vol.listDirectory(folder.id).size)
        assertArrayEquals(payload, readAll(vol, moved.id))

        // 3. Rename file inside subfolder & update its content
        val renamed = vol.renameEntry(folder.id, moved.id, moved.name, "Güncel Rapor.txt")
        val updatedContent = "APFS şifreli disk üzerinde güncellenmiş metin!".toByteArray(Charsets.UTF_8)
        val updated = vol.updateFileContent(folder.id, renamed.id, renamed.name, updatedContent)
        assertArrayEquals(updatedContent, readAll(vol, updated.id))

        // 4. Remount completely fresh with password to verify on-disk persistence & Fletcher-64 integrity
        val remounted = ApfsEncryptedVolume.mountVolume(dev, 0, "MyMacUsbPassword!")
        assertTrue(remounted.isWritable)
        val foundFolder = remounted.listDirectory(remounted.rootDirectoryId).firstOrNull { it.name == "Gizli Klasör" }
        assertNotNull(foundFolder)
        val foundFile = remounted.listDirectory(foundFolder!!.id).firstOrNull { it.name == "Güncel Rapor.txt" }
        assertNotNull(foundFile)
        assertArrayEquals(updatedContent, readAll(remounted, foundFile!!.id))

        // 5. Recursive delete folder -> verify empty & Space Manager free count restored!
        val freeBeforeDelete = DiskCryptoEngine.readLeLong(dev.data, 3 * 4096 + 48 + 24)
        remounted.deleteEntry(remounted.rootDirectoryId, foundFolder.id, foundFolder.name)
        val freeAfterDelete = DiskCryptoEngine.readLeLong(dev.data, 3 * 4096 + 48 + 24)
        assertTrue(freeAfterDelete > freeBeforeDelete)
        assertEquals((128 - 16).toLong(), freeAfterDelete)

        val remounted2 = ApfsEncryptedVolume.mountVolume(dev, 0, "MyMacUsbPassword!")
        assertTrue(remounted2.listDirectory(remounted2.rootDirectoryId).isEmpty())
        assertTrue(dev.flushCount > 0)
    }

    @Test
    fun apfsPlain_btreeRootSplitAndMultiLevelDeleteConsistency() {
        val dev = createSyntheticApfsContainer(isEncrypted = false)
        val vol = ApfsEncryptedVolume.mountVolume(dev, 0, null)
        assertTrue(vol.isWritable)

        // Create 45 empty files -> forces FS Root B-tree root node (4KB) to split into a 2-level B-tree!
        val createdIds = mutableListOf<VirtualUsbEntry>()
        for (i in 1..45) {
            createdIds.add(vol.createFile(vol.rootDirectoryId, "dosya_${"%02d".format(i)}_uzun_isim_testi.txt", ByteArray(0)))
        }
        // Remount fresh and verify all 45 files are visible across split leaf nodes
        val remounted = ApfsEncryptedVolume.mountVolume(dev, 0, null)
        val listed = remounted.listDirectory(remounted.rootDirectoryId)
        assertEquals(45, listed.size)

        // Delete half of them and verify remaining 22 are intact
        for (i in 0 until 23) {
            remounted.deleteEntry(remounted.rootDirectoryId, createdIds[i].id, createdIds[i].name)
        }
        val remountedAfter = ApfsEncryptedVolume.mountVolume(dev, 0, null)
        assertEquals(22, remountedAfter.listDirectory(remountedAfter.rootDirectoryId).size)
    }

    @Test
    fun apfsWithSnapshots_staysSafelyReadOnly() {
        val dev = createSyntheticApfsContainer(isEncrypted = false, numSnapshots = 1L)
        val vol = ApfsEncryptedVolume.mountVolume(dev, 0, null)
        assertFalse(vol.isWritable)
    }
}
