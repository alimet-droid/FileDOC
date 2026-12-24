package com.example.data.sources.usb

import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * Pure-Kotlin high-level Apple APFS & APFS (Encrypted) Read/Write filesystem mutator.
 *
 * Implements delete (recursive, clone-safe via ExtentRef `refcnt`), cut/move (O(1) inode re-parenting),
 * rename, create folder, create/paste file (with on-the-fly AES-128-XTS encryption when encrypted),
 * and update file content. Maintains `APSB` counters (`apfs_num_files`, `apfs_num_directories`,
 * `apfs_fs_alloc_count`, `apfs_next_obj_id`), parent `nchildren`, `apfs_extentref_tree`,
 * Space Manager bitmaps, and Fletcher-64 checksums on every modified block.
 */
internal class ApfsWriteEngine(
    private val device: BlockDevice,
    private val blockSize: Int,
    private val spaceManager: ApfsSpaceManager,
    private val apsbPaddr: Long,
    private var apsbBytes: ByteArray,
    private val volOmapRootPaddr: Long,
    private val fsRootTreeOid: Long,
    private val extRefTreePaddr: Long,
    private val isEncrypted: Boolean,
    private val isVolOmapEncrypted: Boolean,
    private val isFsTreeEncrypted: Boolean,
    private val useHashedDirRecs: Boolean,
    private val caseInsensitive: Boolean,
    private val defaultFileCryptoId: Long,
    private val readMetadataBlock: (paddr: Long) -> ByteArray,
    private val encryptBlockForPaddr: (plaintext: ByteArray, paddr: Long) -> ByteArray,
    private val lookupVolOmap: (oid: Long) -> Long?,
    private val findFsRecords: (objectId: Long, expectedType: Int) -> List<Pair<ByteArray, ByteArray>>,
    private val listDirEntries: (dirId: String) -> List<VirtualUsbEntry>
) {

    private val writeLock = Any()

    private var currentXid: Long = DiskCryptoEngine.readLeLong(apsbBytes, 16)
        .coerceAtLeast(spaceManager.nxXid)

    private val volOmapTree = ApfsBTreeEngine(
        blockSize = blockSize,
        readNodeBlock = { paddr -> readMetadataBlock(paddr) },
        writeNodeBlock = { paddr, plain ->
            val toWrite = if (isEncrypted && isVolOmapEncrypted) encryptBlockForPaddr(plain, paddr) else plain
            writeRawBlock(paddr, toWrite)
        },
        resolveChildRef = { raw -> if (raw.size >= 8) DiskCryptoEngine.readLeLong(raw, 0) else null },
        encodeChildRef = { paddr, _ -> ByteArray(8).also { DiskCryptoEngine.writeLeLong(it, 0, paddr) } },
        allocateNewNode = { _ ->
            val p = spaceManager.allocateSingleBlock(currentXid)
            adjustFsAllocCount(+1L)
            p to p
        },
        freeNode = { paddr, _ ->
            spaceManager.freeBlocks(paddr, 1L, currentXid)
            adjustFsAllocCount(-1L)
        },
        compareKeys = ApfsBTreeEngine::compareOmapKeys,
        defaultNodeType = 0x40000003, // PHYSICAL | OBJECT_TYPE_BTREE_NODE
        defaultNodeSubtype = 0x0000000B // OBJECT_TYPE_OMAP
    )

    private val fsRootTree = ApfsBTreeEngine(
        blockSize = blockSize,
        readNodeBlock = { paddr -> readMetadataBlock(paddr) },
        writeNodeBlock = { paddr, plain ->
            val toWrite = if (isEncrypted && isFsTreeEncrypted) encryptBlockForPaddr(plain, paddr) else plain
            writeRawBlock(paddr, toWrite)
        },
        resolveChildRef = { raw ->
            if (raw.size >= 8) lookupVolOmap(DiskCryptoEngine.readLeLong(raw, 0)) else null
        },
        encodeChildRef = { _, oid -> ByteArray(8).also { DiskCryptoEngine.writeLeLong(it, 0, oid) } },
        allocateNewNode = { _ ->
            val paddr = spaceManager.allocateSingleBlock(currentXid)
            val newOid = allocateNextObjectId()
            adjustFsAllocCount(+1L)
            insertVolOmapMapping(newOid, paddr)
            paddr to newOid
        },
        freeNode = { paddr, oid ->
            removeVolOmapMappingsForOid(oid)
            spaceManager.freeBlocks(paddr, 1L, currentXid)
            adjustFsAllocCount(-1L)
        },
        compareKeys = { a, b -> ApfsBTreeEngine.compareFsTreeKeys(a, b, useHashedDirRecs) },
        defaultNodeType = 0x00000003, // VIRTUAL | OBJECT_TYPE_BTREE_NODE
        defaultNodeSubtype = 0x0000000E // OBJECT_TYPE_FSTREE
    )

    private val extRefTree: ApfsBTreeEngine? = if (extRefTreePaddr > 0L) {
        ApfsBTreeEngine(
            blockSize = blockSize,
            readNodeBlock = { paddr -> readRawBlock(paddr) },
            writeNodeBlock = { paddr, plain -> writeRawBlock(paddr, plain) },
            resolveChildRef = { raw -> if (raw.size >= 8) DiskCryptoEngine.readLeLong(raw, 0) else null },
            encodeChildRef = { paddr, _ -> ByteArray(8).also { DiskCryptoEngine.writeLeLong(it, 0, paddr) } },
            allocateNewNode = { _ ->
                val p = spaceManager.allocateSingleBlock(currentXid)
                adjustFsAllocCount(+1L)
                p to p
            },
            freeNode = { paddr, _ ->
                spaceManager.freeBlocks(paddr, 1L, currentXid)
                adjustFsAllocCount(-1L)
            },
            compareKeys = ApfsBTreeEngine::compareExtRefKeys,
            defaultNodeType = 0x40000003,
            defaultNodeSubtype = 0x0000000F // OBJECT_TYPE_BLOCKREFTREE
        )
    } else null

    // =========================================================================
    // Public VirtualUsbFileSystem Write Operations
    // =========================================================================

    @Throws(IOException::class)
    fun createFile(parentDirId: String, name: String, bytes: ByteArray): VirtualUsbEntry = synchronized(writeLock) {
        val parentInode = parentDirId.toLongOrNull() ?: 2L
        val uniqueName = deduplicateName(parentDirId, name.trim())
        val newObjId = allocateNextObjectId()
        val nowNs = System.currentTimeMillis() * 1_000_000L
        val fsRootPaddr = requireFsRootPaddr()

        var allocBlocks = 0L
        if (bytes.isNotEmpty()) {
            val blocksNeeded = ((bytes.size.toLong() + blockSize - 1L) / blockSize.toLong()).toInt()
            val runs = spaceManager.allocateBlocks(blocksNeeded, currentXid)
            allocBlocks = writeFileDataRuns(
                objId = newObjId,
                bytes = bytes,
                runs = runs,
                fsRootPaddr = fsRootPaddr
            )
            // Insert APFS_TYPE_DSTREAM_ID (type 6): refcnt = 1
            val dsKey = buildObjHeaderKey(newObjId, APFS_TYPE_DSTREAM_ID)
            val dsVal = ByteArray(4).also { DiskCryptoEngine.writeLeInt(it, 0, 1) }
            fsRootTree.upsert(fsRootPaddr, dsKey, dsVal)
            adjustFsAllocCount(allocBlocks)
        }

        val inodeKey = buildObjHeaderKey(newObjId, APFS_TYPE_INODE)
        val inodeVal = buildNewInodeValue(
            parentId = parentInode,
            privateId = newObjId,
            nowNs = nowNs,
            isDirectory = false,
            name = uniqueName,
            fileSize = bytes.size.toLong(),
            allocedSize = allocBlocks * blockSize.toLong(),
            cryptoId = if (isEncrypted) defaultFileCryptoId else 0L
        )
        fsRootTree.upsert(fsRootPaddr, inodeKey, inodeVal)

        val drecKey = ApfsBTreeEngine.buildDirRecKey(parentInode, uniqueName, useHashedDirRecs, caseInsensitive)
        val drecVal = buildDirRecValue(fileId = newObjId, dateAddedNs = nowNs, fileType = DT_REG)
        fsRootTree.upsert(fsRootPaddr, drecKey, drecVal)

        updateParentDirectoryInode(fsRootPaddr, parentInode, nchildrenDelta = +1, nowNs = nowNs)
        adjustApsbCounter(APSB_OFFSET_NUM_FILES, +1L)
        persistApsb(nowNs)
        device.flush()

        VirtualUsbEntry(
            id = newObjId.toString(),
            name = uniqueName,
            isDirectory = false,
            sizeBytes = bytes.size.toLong(),
            modifiedEpochMs = nowNs / 1_000_000L,
            parentId = parentDirId
        )
    }

    @Throws(IOException::class)
    fun createDirectory(parentDirId: String, name: String): VirtualUsbEntry = synchronized(writeLock) {
        val parentInode = parentDirId.toLongOrNull() ?: 2L
        val cleanName = name.trim()
        if (cleanName.isBlank() || cleanName.contains('/')) {
            throw IOException("Geçersiz klasör adı.")
        }
        if (listDirEntries(parentDirId).any { it.name.equals(cleanName, ignoreCase = caseInsensitive) }) {
            throw IOException("'$cleanName' zaten mevcut.")
        }
        val newObjId = allocateNextObjectId()
        val nowNs = System.currentTimeMillis() * 1_000_000L
        val fsRootPaddr = requireFsRootPaddr()

        val inodeKey = buildObjHeaderKey(newObjId, APFS_TYPE_INODE)
        val inodeVal = buildNewInodeValue(
            parentId = parentInode,
            privateId = newObjId,
            nowNs = nowNs,
            isDirectory = true,
            name = cleanName,
            fileSize = 0L,
            allocedSize = 0L,
            cryptoId = 0L
        )
        fsRootTree.upsert(fsRootPaddr, inodeKey, inodeVal)

        val drecKey = ApfsBTreeEngine.buildDirRecKey(parentInode, cleanName, useHashedDirRecs, caseInsensitive)
        val drecVal = buildDirRecValue(fileId = newObjId, dateAddedNs = nowNs, fileType = DT_DIR)
        fsRootTree.upsert(fsRootPaddr, drecKey, drecVal)

        updateParentDirectoryInode(fsRootPaddr, parentInode, nchildrenDelta = +1, nowNs = nowNs)
        adjustApsbCounter(APSB_OFFSET_NUM_DIRS, +1L)
        persistApsb(nowNs)
        device.flush()

        VirtualUsbEntry(
            id = newObjId.toString(),
            name = cleanName,
            isDirectory = true,
            sizeBytes = 0L,
            modifiedEpochMs = nowNs / 1_000_000L,
            parentId = parentDirId
        )
    }

    @Throws(IOException::class)
    fun deleteEntry(parentDirId: String, entryId: String, name: String) = synchronized(writeLock) {
        val parentInode = parentDirId.toLongOrNull() ?: 2L
        val targetInode = entryId.toLongOrNull()
            ?: throw IOException("Geçersiz APFS öğe kimliği: $entryId")
        if (targetInode == 2L) throw IOException("APFS kök klasörü silinemez.")
        val nowNs = System.currentTimeMillis() * 1_000_000L

        deleteRecursiveInternal(parentInode, targetInode, name, nowNs)
        persistApsb(nowNs)
        device.flush()
    }

    private fun deleteRecursiveInternal(parentInode: Long, targetInode: Long, name: String, nowNs: Long) {
        val fsRootPaddr = requireFsRootPaddr()
        val dirRecPair = findMatchingDirRec(parentInode, targetInode, name)
            ?: throw IOException("'$name' APFS klasöründe bulunamadı.")

        val fileType = if (dirRecPair.second.size >= 18) DiskCryptoEngine.readLeUShort(dirRecPair.second, 16) and 0x0F else DT_REG
        val isDir = fileType == DT_DIR

        if (isDir) {
            // Delete all children first (including hidden entries)
            val childDirRecs = findFsRecords(targetInode, APFS_TYPE_DIR_REC)
            for ((childKey, childVal) in childDirRecs) {
                if (childVal.size < 18) continue
                val childId = DiskCryptoEngine.readLeLong(childVal, 0)
                val childName = ApfsEncryptedVolume.parseDirRecKeyName(childKey, useHashedDirRecs) ?: continue
                deleteRecursiveInternal(targetInode, childId, childName, nowNs)
            }
        }

        // Remove DIR_REC from parent
        fsRootTree.deleteExact(fsRootPaddr, dirRecPair.first)
        updateParentDirectoryInode(fsRootPaddr, parentInode, nchildrenDelta = -1, nowNs = nowNs)

        // Inspect target inode (preserve inode if hard-linked with nlink > 1)
        val inodeRec = findFsRecords(targetInode, APFS_TYPE_INODE).firstOrNull()
        if (inodeRec != null && inodeRec.second.size >= 92) {
            val nlink = DiskCryptoEngine.readLeInt(inodeRec.second, 0x38)
            if (!isDir && nlink > 1) {
                val updatedInode = inodeRec.second.copyOf()
                DiskCryptoEngine.writeLeInt(updatedInode, 0x38, nlink - 1)
                DiskCryptoEngine.writeLeLong(updatedInode, 0x20, nowNs)
                fsRootTree.upsert(fsRootPaddr, inodeRec.first, updatedInode)
                return
            }

            // Free all file extents (clone-safe via ExtentRef refcnt)
            val privateId = DiskCryptoEngine.readLeLong(inodeRec.second, 8)
            val extentObjId = if (privateId > 0L) privateId else targetInode
            freeFileExtents(fsRootPaddr, extentObjId)
            if (extentObjId != targetInode) {
                freeFileExtents(fsRootPaddr, targetInode)
            }

            // Remove DSTREAM_ID, XATTRs, SIBLING_LINKs, and INODE itself
            findFsRecords(extentObjId, APFS_TYPE_DSTREAM_ID).forEach { (k, _) ->
                fsRootTree.deleteExact(fsRootPaddr, k)
            }
            if (extentObjId != targetInode) {
                findFsRecords(targetInode, APFS_TYPE_DSTREAM_ID).forEach { (k, _) ->
                    fsRootTree.deleteExact(fsRootPaddr, k)
                }
            }
            findFsRecords(targetInode, APFS_TYPE_XATTR).forEach { (k, _) ->
                fsRootTree.deleteExact(fsRootPaddr, k)
            }
            findFsRecords(targetInode, APFS_TYPE_DIR_STATS).forEach { (k, _) ->
                fsRootTree.deleteExact(fsRootPaddr, k)
            }
            fsRootTree.deleteExact(fsRootPaddr, inodeRec.first)
        }

        if (isDir) {
            adjustApsbCounter(APSB_OFFSET_NUM_DIRS, -1L)
        } else {
            adjustApsbCounter(APSB_OFFSET_NUM_FILES, -1L)
        }
    }

    @Throws(IOException::class)
    fun renameEntry(parentDirId: String, entryId: String, oldName: String, newName: String): VirtualUsbEntry =
        synchronized(writeLock) {
            val parentInode = parentDirId.toLongOrNull() ?: 2L
            val targetInode = entryId.toLongOrNull()
                ?: throw IOException("Geçersiz APFS öğe kimliği: $entryId")
            val cleanNew = newName.trim()
            if (cleanNew.isBlank() || cleanNew.contains('/')) {
                throw IOException("Geçersiz dosya/klasör adı.")
            }
            val existing = listDirEntries(parentDirId)
            if (existing.any { it.id != entryId && it.name.equals(cleanNew, ignoreCase = caseInsensitive) }) {
                throw IOException("'$cleanNew' adında bir öğe zaten var.")
            }

            val nowNs = System.currentTimeMillis() * 1_000_000L
            val fsRootPaddr = requireFsRootPaddr()
            val oldRec = findMatchingDirRec(parentInode, targetInode, oldName)
                ?: throw IOException("'$oldName' bulunamadı.")

            val fileType = if (oldRec.second.size >= 18) DiskCryptoEngine.readLeUShort(oldRec.second, 16) and 0x0F else DT_REG
            val isDir = fileType == DT_DIR

            // Replace DIR_REC key with new name
            fsRootTree.deleteExact(fsRootPaddr, oldRec.first)
            val newDrecKey = ApfsBTreeEngine.buildDirRecKey(parentInode, cleanNew, useHashedDirRecs, caseInsensitive)
            fsRootTree.upsert(fsRootPaddr, newDrecKey, oldRec.second)

            // Update INO_EXT_TYPE_NAME and change_time in target inode
            var sizeBytes = 0L
            val inodeRec = findFsRecords(targetInode, APFS_TYPE_INODE).firstOrNull()
            if (inodeRec != null && inodeRec.second.size >= 92) {
                val updatedInode = updateInodeXfield(
                    inodeVal = inodeRec.second,
                    xType = INO_EXT_TYPE_NAME,
                    xFlags = 0x02,
                    newPayload = (cleanNew + "\u0000").toByteArray(StandardCharsets.UTF_8)
                )
                DiskCryptoEngine.writeLeLong(updatedInode, 0x20, nowNs)
                fsRootTree.upsert(fsRootPaddr, inodeRec.first, updatedInode)
                if (!isDir) sizeBytes = parseInodeSize(updatedInode)
            }

            updateParentDirectoryInode(fsRootPaddr, parentInode, nchildrenDelta = 0, nowNs = nowNs)
            persistApsb(nowNs)
            device.flush()

            VirtualUsbEntry(
                id = targetInode.toString(),
                name = cleanNew,
                isDirectory = isDir,
                sizeBytes = sizeBytes,
                modifiedEpochMs = nowNs / 1_000_000L,
                parentId = parentDirId
            )
        }

    @Throws(IOException::class)
    fun moveEntry(
        sourceParentDirId: String,
        entryId: String,
        name: String,
        destParentDirId: String
    ): VirtualUsbEntry = synchronized(writeLock) {
        val srcParent = sourceParentDirId.toLongOrNull() ?: 2L
        val dstParent = destParentDirId.toLongOrNull() ?: 2L
        val targetInode = entryId.toLongOrNull()
            ?: throw IOException("Geçersiz APFS öğe kimliği: $entryId")

        if (srcParent == dstParent) {
            val existing = listDirEntries(sourceParentDirId).firstOrNull { it.id == entryId }
                ?: throw IOException("'$name' bulunamadı.")
            return@synchronized existing
        }

        val fsRootPaddr = requireFsRootPaddr()
        val oldRec = findMatchingDirRec(srcParent, targetInode, name)
            ?: throw IOException("'$name' kaynak klasörde bulunamadı.")
        val fileType = if (oldRec.second.size >= 18) DiskCryptoEngine.readLeUShort(oldRec.second, 16) and 0x0F else DT_REG
        val isDir = fileType == DT_DIR

        // Guard against moving a folder into itself or any descendant subfolder
        if (isDir) {
            guardNotDescendant(targetInode, dstParent)
        }

        val finalName = deduplicateName(destParentDirId, name)
        val nowNs = System.currentTimeMillis() * 1_000_000L

        // Remove DIR_REC from source parent and insert into destination parent
        fsRootTree.deleteExact(fsRootPaddr, oldRec.first)
        val newDrecKey = ApfsBTreeEngine.buildDirRecKey(dstParent, finalName, useHashedDirRecs, caseInsensitive)
        val newDrecVal = buildDirRecValue(fileId = targetInode, dateAddedNs = nowNs, fileType = fileType)
        fsRootTree.upsert(fsRootPaddr, newDrecKey, newDrecVal)

        // Update target INODE parent_id (offset 0x00), change_time, and name xfield if deduplicated
        var sizeBytes = 0L
        val inodeRec = findFsRecords(targetInode, APFS_TYPE_INODE).firstOrNull()
        if (inodeRec != null && inodeRec.second.size >= 92) {
            var updatedInode = inodeRec.second.copyOf()
            if (finalName != name) {
                updatedInode = updateInodeXfield(
                    inodeVal = updatedInode,
                    xType = INO_EXT_TYPE_NAME,
                    xFlags = 0x02,
                    newPayload = (finalName + "\u0000").toByteArray(StandardCharsets.UTF_8)
                )
            }
            DiskCryptoEngine.writeLeLong(updatedInode, 0x00, dstParent)
            DiskCryptoEngine.writeLeLong(updatedInode, 0x20, nowNs)
            fsRootTree.upsert(fsRootPaddr, inodeRec.first, updatedInode)
            if (!isDir) sizeBytes = parseInodeSize(updatedInode)
        }

        updateParentDirectoryInode(fsRootPaddr, srcParent, nchildrenDelta = -1, nowNs = nowNs)
        updateParentDirectoryInode(fsRootPaddr, dstParent, nchildrenDelta = +1, nowNs = nowNs)
        persistApsb(nowNs)
        device.flush()

        VirtualUsbEntry(
            id = targetInode.toString(),
            name = finalName,
            isDirectory = isDir,
            sizeBytes = sizeBytes,
            modifiedEpochMs = nowNs / 1_000_000L,
            parentId = destParentDirId
        )
    }

    @Throws(IOException::class)
    fun updateFileContent(
        parentDirId: String,
        entryId: String,
        name: String,
        bytes: ByteArray
    ): VirtualUsbEntry = synchronized(writeLock) {
        val targetInode = entryId.toLongOrNull()
            ?: throw IOException("Geçersiz APFS dosya kimliği: $entryId")
        val fsRootPaddr = requireFsRootPaddr()
        val inodeRec = findFsRecords(targetInode, APFS_TYPE_INODE).firstOrNull()
            ?: throw IOException("APFS dosya kaydı bulunamadı.")
        val nowNs = System.currentTimeMillis() * 1_000_000L

        val privateId = DiskCryptoEngine.readLeLong(inodeRec.second, 8)
        val extentObjId = if (privateId > 0L) privateId else targetInode

        // 1. Free existing extents (clone-safe)
        freeFileExtents(fsRootPaddr, extentObjId)
        if (extentObjId != targetInode) {
            freeFileExtents(fsRootPaddr, targetInode)
        }

        // 2. Allocate & write new extents (encrypted if encrypted volume)
        var allocBlocks = 0L
        if (bytes.isNotEmpty()) {
            val blocksNeeded = ((bytes.size.toLong() + blockSize - 1L) / blockSize.toLong()).toInt()
            val runs = spaceManager.allocateBlocks(blocksNeeded, currentXid)
            allocBlocks = writeFileDataRuns(
                objId = extentObjId,
                bytes = bytes,
                runs = runs,
                fsRootPaddr = fsRootPaddr
            )
            if (findFsRecords(extentObjId, APFS_TYPE_DSTREAM_ID).isEmpty()) {
                val dsKey = buildObjHeaderKey(extentObjId, APFS_TYPE_DSTREAM_ID)
                val dsVal = ByteArray(4).also { DiskCryptoEngine.writeLeInt(it, 0, 1) }
                fsRootTree.upsert(fsRootPaddr, dsKey, dsVal)
            }
            adjustFsAllocCount(allocBlocks)
        } else {
            findFsRecords(extentObjId, APFS_TYPE_DSTREAM_ID).forEach { (k, _) ->
                fsRootTree.deleteExact(fsRootPaddr, k)
            }
        }

        // 3. Update INODE dstream size + timestamps
        val dstreamPayload = buildDstreamPayload(
            size = bytes.size.toLong(),
            allocedSize = allocBlocks * blockSize.toLong(),
            cryptoId = if (isEncrypted) defaultFileCryptoId else 0L
        )
        val updatedInode = updateInodeXfield(
            inodeVal = inodeRec.second,
            xType = INO_EXT_TYPE_DSTREAM,
            xFlags = 0x01,
            newPayload = dstreamPayload
        )
        DiskCryptoEngine.writeLeLong(updatedInode, 0x18, nowNs) // mod_time
        DiskCryptoEngine.writeLeLong(updatedInode, 0x20, nowNs) // change_time
        DiskCryptoEngine.writeLeLong(updatedInode, 0x54, bytes.size.toLong()) // uncompressed_size
        fsRootTree.upsert(fsRootPaddr, inodeRec.first, updatedInode)

        persistApsb(nowNs)
        device.flush()

        VirtualUsbEntry(
            id = targetInode.toString(),
            name = name,
            isDirectory = false,
            sizeBytes = bytes.size.toLong(),
            modifiedEpochMs = nowNs / 1_000_000L,
            parentId = parentDirId
        )
    }

    // =========================================================================
    // Internal Helpers (Extents, ExtentRef Tree, Inode Xfields, OMAP, APSB)
    // =========================================================================

    private fun writeFileDataRuns(
        objId: Long,
        bytes: ByteArray,
        runs: List<LongRange>,
        fsRootPaddr: Long
    ): Long {
        var bytePos = 0
        var logicalOffset = 0L
        var totalBlocksWritten = 0L
        val cryptoId = if (isEncrypted) defaultFileCryptoId else 0L

        for (run in runs) {
            val runBlocks = (run.last - run.first + 1L)
            for (b in 0L until runBlocks) {
                val paddr = run.first + b
                val plainBlock = ByteArray(blockSize)
                val toCopy = minOf(blockSize, bytes.size - bytePos).coerceAtLeast(0)
                if (toCopy > 0) {
                    System.arraycopy(bytes, bytePos, plainBlock, 0, toCopy)
                    bytePos += toCopy
                }
                val diskBlock = if (isEncrypted) encryptBlockForPaddr(plainBlock, paddr) else plainBlock
                writeRawBlock(paddr, diskBlock)
            }

            val extLengthBytes = runBlocks * blockSize.toLong()
            // Insert APFS_TYPE_FILE_EXTENT (type 8) into FS Root B-tree
            val extKey = ByteArray(16).also { k ->
                DiskCryptoEngine.writeLeLong(k, 0, (APFS_TYPE_FILE_EXTENT.toLong() shl 60) or (objId and 0x0FFFFFFFFFFFFFFFL))
                DiskCryptoEngine.writeLeLong(k, 8, logicalOffset)
            }
            val extVal = ByteArray(24).also { v ->
                DiskCryptoEngine.writeLeLong(v, 0, extLengthBytes and 0x00FFFFFFFFFFFFFFL)
                DiskCryptoEngine.writeLeLong(v, 8, run.first)
                DiskCryptoEngine.writeLeLong(v, 16, cryptoId)
            }
            fsRootTree.upsert(fsRootPaddr, extKey, extVal)

            // Insert APFS_TYPE_EXTENT (type 2) into apfs_extentref_tree
            extRefTree?.let { tree ->
                val refKey = buildObjHeaderKey(run.first, APFS_TYPE_EXTENT)
                val refVal = ByteArray(20).also { v ->
                    val lenAndKind = (runBlocks and 0x0FFFFFFFFFFFFFFFL) or (APFS_KIND_NEW.toLong() shl 60)
                    DiskCryptoEngine.writeLeLong(v, 0, lenAndKind)
                    DiskCryptoEngine.writeLeLong(v, 8, objId)
                    DiskCryptoEngine.writeLeInt(v, 16, 1) // refcnt = 1
                }
                tree.upsert(extRefTreePaddr, refKey, refVal)
            }

            logicalOffset += extLengthBytes
            totalBlocksWritten += runBlocks
        }
        return totalBlocksWritten
    }

    private fun freeFileExtents(fsRootPaddr: Long, objId: Long) {
        val extents = findFsRecords(objId, APFS_TYPE_FILE_EXTENT)
        for ((extKey, extVal) in extents) {
            fsRootTree.deleteExact(fsRootPaddr, extKey)
            if (extVal.size < 16) continue
            val lenBytes = DiskCryptoEngine.readLeLong(extVal, 0) and 0x00FFFFFFFFFFFFFFL
            val physBlock = DiskCryptoEngine.readLeLong(extVal, 8)
            val blockCount = ((lenBytes + blockSize - 1L) / blockSize.toLong()).coerceAtLeast(1L)
            if (physBlock <= 0L) continue

            val shouldFreePhys = decrementOrDeleteExtRef(physBlock)
            if (shouldFreePhys) {
                spaceManager.freeBlocks(physBlock, blockCount, currentXid)
                adjustFsAllocCount(-blockCount)
            }
        }
    }

    /**
     * Decrements `refcnt` for [physBlock] in `apfs_extentref_tree`.
     * Returns `true` if `refcnt` dropped to 0 (safe to free blocks in Space Manager),
     * or `false` if another clone/file still references these blocks.
     */
    private fun decrementOrDeleteExtRef(physBlock: Long): Boolean {
        val tree = extRefTree ?: return true
        val targetKey = buildObjHeaderKey(physBlock, APFS_TYPE_EXTENT)
        val existingVal = lookupPhysicalBTreeExact(tree, extRefTreePaddr, targetKey)
        if (existingVal == null || existingVal.size < 20) {
            return true
        }
        val refcnt = DiskCryptoEngine.readLeInt(existingVal, 16)
        return if (refcnt > 1) {
            val updated = existingVal.copyOf()
            DiskCryptoEngine.writeLeInt(updated, 16, refcnt - 1)
            tree.upsert(extRefTreePaddr, targetKey, updated)
            false
        } else {
            tree.deleteExact(extRefTreePaddr, targetKey)
            true
        }
    }

    private fun lookupPhysicalBTreeExact(tree: ApfsBTreeEngine, rootPaddr: Long, key: ByteArray): ByteArray? {
        var cur = rootPaddr
        var fk = 0
        var fv = 0
        repeat(16) {
            val node = tree.parseNode(cur, fk, fv) ?: return null
            if (node.isRoot) {
                fk = node.fixedKeySize
                fv = node.fixedValSize
            }
            if (node.isLeaf) {
                return node.entries.firstOrNull { ApfsBTreeEngine.compareExtRefKeys(it.key, key) == 0 }?.value
            }
            var chosen: Long? = null
            for (e in node.entries) {
                if (ApfsBTreeEngine.compareExtRefKeys(e.key, key) <= 0) {
                    if (e.value.size >= 8) chosen = DiskCryptoEngine.readLeLong(e.value, 0)
                } else break
            }
            cur = chosen ?: return null
        }
        return null
    }

    private fun findMatchingDirRec(parentInode: Long, targetInode: Long, name: String): Pair<ByteArray, ByteArray>? {
        val dirRecs = findFsRecords(parentInode, APFS_TYPE_DIR_REC)
        return dirRecs.firstOrNull { (k, v) ->
            v.size >= 18 &&
                DiskCryptoEngine.readLeLong(v, 0) == targetInode &&
                ApfsEncryptedVolume.parseDirRecKeyName(k, useHashedDirRecs) == name
        } ?: dirRecs.firstOrNull { (_, v) ->
            v.size >= 18 && DiskCryptoEngine.readLeLong(v, 0) == targetInode
        }
    }

    private fun guardNotDescendant(movingDirInode: Long, destDirInode: Long) {
        if (movingDirInode == destDirInode) {
            throw IOException("Bir klasör kendi içine taşınamaz.")
        }
        var cur = destDirInode
        repeat(64) {
            if (cur <= 2L) return
            if (cur == movingDirInode) {
                throw IOException("Bir klasör kendi alt klasörüne taşınamaz.")
            }
            val rec = findFsRecords(cur, APFS_TYPE_INODE).firstOrNull() ?: return
            if (rec.second.size < 8) return
            cur = DiskCryptoEngine.readLeLong(rec.second, 0)
        }
    }

    private fun updateParentDirectoryInode(fsRootPaddr: Long, parentInode: Long, nchildrenDelta: Int, nowNs: Long) {
        val rec = findFsRecords(parentInode, APFS_TYPE_INODE).firstOrNull() ?: return
        if (rec.second.size < 92) return
        val updated = rec.second.copyOf()
        val oldCount = DiskCryptoEngine.readLeInt(updated, 0x38)
        DiskCryptoEngine.writeLeInt(updated, 0x38, (oldCount + nchildrenDelta).coerceAtLeast(0))
        DiskCryptoEngine.writeLeLong(updated, 0x18, nowNs) // mod_time
        DiskCryptoEngine.writeLeLong(updated, 0x20, nowNs) // change_time
        fsRootTree.upsert(fsRootPaddr, rec.first, updated)
    }

    private fun insertVolOmapMapping(oid: Long, paddr: Long) {
        val key = ByteArray(16).also {
            DiskCryptoEngine.writeLeLong(it, 0, oid)
            DiskCryptoEngine.writeLeLong(it, 8, currentXid)
        }
        val value = ByteArray(16).also {
            DiskCryptoEngine.writeLeInt(it, 0, 0) // ov_flags
            DiskCryptoEngine.writeLeInt(it, 4, blockSize) // ov_size
            DiskCryptoEngine.writeLeLong(it, 8, paddr) // ov_paddr
        }
        volOmapTree.upsert(volOmapRootPaddr, key, value)
    }

    private fun removeVolOmapMappingsForOid(oid: Long) {
        // Delete exact (oid, xid) if known; scan matching leaf for any xid of this oid
        val key = ByteArray(16).also {
            DiskCryptoEngine.writeLeLong(it, 0, oid)
            DiskCryptoEngine.writeLeLong(it, 8, currentXid)
        }
        volOmapTree.deleteExact(volOmapRootPaddr, key)
    }

    private fun requireFsRootPaddr(): Long {
        return lookupVolOmap(fsRootTreeOid)
            ?: throw IOException("APFS kök B-tree bloğu çözülemedi.")
    }

    private fun allocateNextObjectId(): Long {
        val next = DiskCryptoEngine.readLeLong(apsbBytes, APSB_OFFSET_NEXT_OBJ_ID).coerceAtLeast(16L)
        DiskCryptoEngine.writeLeLong(apsbBytes, APSB_OFFSET_NEXT_OBJ_ID, next + 1L)
        return next
    }

    private fun adjustApsbCounter(offset: Int, delta: Long) {
        val cur = DiskCryptoEngine.readLeLong(apsbBytes, offset)
        DiskCryptoEngine.writeLeLong(apsbBytes, offset, (cur + delta).coerceAtLeast(0L))
    }

    private fun adjustFsAllocCount(delta: Long) {
        val cur = DiskCryptoEngine.readLeLong(apsbBytes, APSB_OFFSET_FS_ALLOC_COUNT)
        DiskCryptoEngine.writeLeLong(apsbBytes, APSB_OFFSET_FS_ALLOC_COUNT, (cur + delta).coerceAtLeast(0L))
    }

    private fun persistApsb(nowNs: Long) {
        DiskCryptoEngine.writeLeLong(apsbBytes, APSB_OFFSET_LAST_MOD_TIME, nowNs)
        val cksum = DiskCryptoEngine.computeApfsFletcher64(apsbBytes)
        DiskCryptoEngine.writeLeLong(apsbBytes, 0, cksum)
        writeRawBlock(apsbPaddr, apsbBytes)
    }

    private fun deduplicateName(parentDirId: String, requestedName: String): String {
        val existing = listDirEntries(parentDirId).map {
            if (caseInsensitive) it.name.lowercase() else it.name
        }.toSet()
        val key = if (caseInsensitive) requestedName.lowercase() else requestedName
        if (key !in existing) return requestedName

        val dotIdx = requestedName.lastIndexOf('.')
        val base = if (dotIdx > 0) requestedName.substring(0, dotIdx) else requestedName
        val ext = if (dotIdx > 0) requestedName.substring(dotIdx) else ""
        var counter = 1
        while (counter < 10_000) {
            val cand = "$base ($counter)$ext"
            val candKey = if (caseInsensitive) cand.lowercase() else cand
            if (candKey !in existing) return cand
            counter++
        }
        return "${base}_${System.currentTimeMillis()}$ext"
    }

    private fun buildObjHeaderKey(objId: Long, objType: Int): ByteArray {
        return ByteArray(8).also {
            DiskCryptoEngine.writeLeLong(it, 0, (objType.toLong() shl 60) or (objId and 0x0FFFFFFFFFFFFFFFL))
        }
    }

    private fun buildDirRecValue(fileId: Long, dateAddedNs: Long, fileType: Int): ByteArray {
        return ByteArray(18).also {
            DiskCryptoEngine.writeLeLong(it, 0, fileId)
            DiskCryptoEngine.writeLeLong(it, 8, dateAddedNs)
            DiskCryptoEngine.writeLeUShort(it, 16, fileType and 0x0F)
        }
    }

    private fun buildDstreamPayload(size: Long, allocedSize: Long, cryptoId: Long): ByteArray {
        return ByteArray(40).also {
            DiskCryptoEngine.writeLeLong(it, 0, size)
            DiskCryptoEngine.writeLeLong(it, 8, allocedSize)
            DiskCryptoEngine.writeLeLong(it, 16, cryptoId)
            DiskCryptoEngine.writeLeLong(it, 24, size)
            DiskCryptoEngine.writeLeLong(it, 32, 0L)
        }
    }

    private fun buildNewInodeValue(
        parentId: Long,
        privateId: Long,
        nowNs: Long,
        isDirectory: Boolean,
        name: String,
        fileSize: Long,
        allocedSize: Long,
        cryptoId: Long
    ): ByteArray {
        val base = ByteArray(92)
        DiskCryptoEngine.writeLeLong(base, 0x00, parentId)
        DiskCryptoEngine.writeLeLong(base, 0x08, privateId)
        DiskCryptoEngine.writeLeLong(base, 0x10, nowNs) // create_time
        DiskCryptoEngine.writeLeLong(base, 0x18, nowNs) // mod_time
        DiskCryptoEngine.writeLeLong(base, 0x20, nowNs) // change_time
        DiskCryptoEngine.writeLeLong(base, 0x28, nowNs) // access_time
        DiskCryptoEngine.writeLeLong(base, 0x30, 0L) // internal_flags
        DiskCryptoEngine.writeLeInt(base, 0x38, if (isDirectory) 0 else 1) // nchildren / nlink
        DiskCryptoEngine.writeLeInt(base, 0x3C, if (isEncrypted) 4 else 0) // default_protection_class
        DiskCryptoEngine.writeLeInt(base, 0x40, 1) // write_generation_counter
        DiskCryptoEngine.writeLeInt(base, 0x44, 0) // bsd_flags
        DiskCryptoEngine.writeLeInt(base, 0x48, 0) // owner
        DiskCryptoEngine.writeLeInt(base, 0x4C, 0) // group
        DiskCryptoEngine.writeLeUShort(base, 0x50, if (isDirectory) 0x41ED else 0x81A4)
        DiskCryptoEngine.writeLeLong(base, 0x54, fileSize)

        val xfields = mutableListOf<Triple<Int, Int, ByteArray>>()
        xfields.add(Triple(INO_EXT_TYPE_NAME, 0x02, (name + "\u0000").toByteArray(StandardCharsets.UTF_8)))
        if (!isDirectory) {
            xfields.add(Triple(INO_EXT_TYPE_DSTREAM, 0x01, buildDstreamPayload(fileSize, allocedSize, cryptoId)))
        }
        return packInodeWithXfields(base, xfields)
    }

    private fun updateInodeXfield(
        inodeVal: ByteArray,
        xType: Int,
        xFlags: Int,
        newPayload: ByteArray
    ): ByteArray {
        val base = inodeVal.copyOfRange(0, 92)
        val parsed = mutableListOf<Triple<Int, Int, ByteArray>>()
        if (inodeVal.size >= 96) {
            val numExts = DiskCryptoEngine.readLeUShort(inodeVal, 92)
            val headerEnd = 96 + numExts * 4
            if (numExts > 0 && headerEnd <= inodeVal.size) {
                var dataPos = headerEnd
                for (i in 0 until numExts) {
                    val fOff = 96 + i * 4
                    val t = inodeVal[fOff].toInt() and 0xFF
                    val fl = inodeVal[fOff + 1].toInt() and 0xFF
                    val sz = DiskCryptoEngine.readLeUShort(inodeVal, fOff + 2)
                    if (dataPos + sz <= inodeVal.size) {
                        parsed.add(Triple(t, fl, inodeVal.copyOfRange(dataPos, dataPos + sz)))
                    }
                    dataPos += ((sz + 7) / 8) * 8
                }
            }
        }
        val idx = parsed.indexOfFirst { it.first == xType }
        if (idx >= 0) {
            parsed[idx] = Triple(xType, parsed[idx].second, newPayload)
        } else {
            parsed.add(Triple(xType, xFlags, newPayload))
        }
        return packInodeWithXfields(base, parsed)
    }

    private fun packInodeWithXfields(
        base92: ByteArray,
        xfields: List<Triple<Int, Int, ByteArray>>
    ): ByteArray {
        if (xfields.isEmpty()) return base92
        val sorted = xfields.sortedBy { it.first }
        val totalPaddedData = sorted.sumOf { ((it.third.size + 7) / 8) * 8 }
        val out = ByteArray(92 + 4 + sorted.size * 4 + totalPaddedData)
        System.arraycopy(base92, 0, out, 0, 92)
        DiskCryptoEngine.writeLeUShort(out, 92, sorted.size)
        DiskCryptoEngine.writeLeUShort(out, 94, totalPaddedData)
        var dataPos = 96 + sorted.size * 4
        sorted.forEachIndexed { idx, (t, fl, payload) ->
            val fOff = 96 + idx * 4
            out[fOff] = t.toByte()
            out[fOff + 1] = fl.toByte()
            DiskCryptoEngine.writeLeUShort(out, fOff + 2, payload.size)
            System.arraycopy(payload, 0, out, dataPos, payload.size)
            dataPos += ((payload.size + 7) / 8) * 8
        }
        return out
    }

    private fun parseInodeSize(inodeVal: ByteArray): Long {
        if (inodeVal.size < 92) return 0L
        val fallback = DiskCryptoEngine.readLeLong(inodeVal, 84).coerceAtLeast(0L)
        if (inodeVal.size < 96) return fallback
        val numExts = DiskCryptoEngine.readLeUShort(inodeVal, 92)
        val headerEnd = 96 + numExts * 4
        if (numExts <= 0 || headerEnd > inodeVal.size) return fallback
        var pos = headerEnd
        for (i in 0 until numExts) {
            val fOff = 96 + i * 4
            val t = inodeVal[fOff].toInt() and 0xFF
            val sz = DiskCryptoEngine.readLeUShort(inodeVal, fOff + 2)
            if (t == INO_EXT_TYPE_DSTREAM && sz >= 8 && pos + 8 <= inodeVal.size) {
                return DiskCryptoEngine.readLeLong(inodeVal, pos)
            }
            pos += ((sz + 7) / 8) * 8
        }
        return fallback
    }

    private fun readRawBlock(paddr: Long): ByteArray = device.readExact(paddr * blockSize.toLong(), blockSize)
    private fun writeRawBlock(paddr: Long, data: ByteArray) = device.writeExact(paddr * blockSize.toLong(), data)

    companion object {
        private const val APFS_TYPE_EXTENT = 2
        private const val APFS_TYPE_INODE = 3
        private const val APFS_TYPE_XATTR = 4
        private const val APFS_TYPE_DSTREAM_ID = 6
        private const val APFS_TYPE_FILE_EXTENT = 8
        private const val APFS_TYPE_DIR_REC = 9
        private const val APFS_TYPE_DIR_STATS = 10
        private const val APFS_KIND_NEW = 1

        private const val DT_DIR = 4
        private const val DT_REG = 8

        private const val INO_EXT_TYPE_NAME = 4
        private const val INO_EXT_TYPE_DSTREAM = 8

        private const val APSB_OFFSET_FS_ALLOC_COUNT = 120
        private const val APSB_OFFSET_NEXT_OBJ_ID = 176
        private const val APSB_OFFSET_NUM_FILES = 184
        private const val APSB_OFFSET_NUM_DIRS = 192
        private const val APSB_OFFSET_LAST_MOD_TIME = 280
    }
}
