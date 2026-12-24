package com.example.data.sources.usb

import java.io.IOException
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.util.Locale

/**
 * Pure-Kotlin spec-compliant APFS B-tree mutator supporting both variable-size KV B-trees
 * (FS Root B-tree, ExtentRef B-tree) and fixed-size KV B-trees (Object Map B-trees).
 *
 * Handles exact APFS key sorting, Apple CRC32C UTF-32LE filename hashing, node serialization with
 * Fletcher-64 checksums, automatic leaf/internal splits, root promotion, separator updates, and
 * `btree_info_t` (`bt_key_count`, `bt_node_count`, `bt_longest_key`, `bt_longest_val`) maintenance.
 */
internal class ApfsBTreeEngine(
    private val blockSize: Int,
    private val readNodeBlock: (paddr: Long) -> ByteArray,
    private val writeNodeBlock: (paddr: Long, plaintextBlock: ByteArray) -> Unit,
    private val resolveChildRef: (rawVal: ByteArray) -> Long?,
    private val encodeChildRef: (childPaddr: Long, childOid: Long) -> ByteArray,
    private val allocateNewNode: (level: Int) -> Pair<Long, Long>, // returns (paddr, oid)
    private val freeNode: (paddr: Long, oid: Long) -> Unit,
    private val compareKeys: (ByteArray, ByteArray) -> Int,
    private val defaultNodeType: Int,
    private val defaultNodeSubtype: Int
) {

    data class KvEntry(val key: ByteArray, val value: ByteArray)

    data class ParsedNode(
        val paddr: Long,
        val oid: Long,
        val xid: Long,
        val objType: Int,
        val objSubtype: Int,
        val flags: Int,
        val level: Int,
        val fixedKeySize: Int,
        val fixedValSize: Int,
        val entries: MutableList<KvEntry>,
        val btreeInfo: ByteArray? // 40 bytes if BTNODE_ROOT
    ) {
        val isRoot: Boolean get() = (flags and BTNODE_ROOT) != 0
        val isLeaf: Boolean get() = (flags and BTNODE_LEAF) != 0
        val isFixedKv: Boolean get() = (flags and BTNODE_FIXED_KV_SIZE) != 0
    }

    private data class PathFrame(
        val node: ParsedNode,
        val childIndex: Int
    )

    /**
     * Inserts or replaces [key] -> [value] in the B-tree rooted at [rootPaddr].
     * Returns the (possibly new, if root split occurred) root physical block address.
     */
    @Throws(IOException::class)
    fun upsert(rootPaddr: Long, key: ByteArray, value: ByteArray): Long {
        val path = mutableListOf<PathFrame>()
        var curPaddr = rootPaddr
        var rootFixedKeySize = 0
        var rootFixedValSize = 0
        var rootInfo: ByteArray? = null

        var leaf: ParsedNode
        while (true) {
            val node = parseNode(curPaddr, rootFixedKeySize, rootFixedValSize)
                ?: throw IOException("APFS B-tree düğümü okunamadı (paddr=$curPaddr).")
            if (node.isRoot && node.btreeInfo != null) {
                rootInfo = node.btreeInfo.copyOf()
                rootFixedKeySize = node.fixedKeySize
                rootFixedValSize = node.fixedValSize
            }
            if (node.isLeaf) {
                leaf = node
                break
            }
            val childIdx = findChildIndexForKey(node.entries, key)
            val childPaddr = resolveChildRef(node.entries[childIdx].value)
                ?: throw IOException("APFS B-tree alt düğüm adresi çözülemedi.")
            path.add(PathFrame(node, childIdx))
            curPaddr = childPaddr
        }

        val info = rootInfo ?: ByteArray(40)
        // Find insertion or replacement index in leaf
        var idx = 0
        var replaced = false
        while (idx < leaf.entries.size) {
            val cmp = compareKeys(leaf.entries[idx].key, key)
            if (cmp == 0) {
                leaf.entries[idx] = KvEntry(key, value)
                replaced = true
                break
            } else if (cmp > 0) {
                break
            }
            idx++
        }
        if (!replaced) {
            leaf.entries.add(idx, KvEntry(key, value))
            adjustKeyCount(info, +1L)
        }
        updateLongestMetrics(info, key.size, value.size)

        // If the first key of a non-root leaf changed, update parent separator key
        if (idx == 0 && path.isNotEmpty()) {
            val parent = path.last().node
            val cIdx = path.last().childIndex
            if (cIdx in parent.entries.indices) {
                parent.entries[cIdx] = KvEntry(key, parent.entries[cIdx].value)
            }
        }

        // Check if leaf fits; if not, split bottom-up
        if (fitsInBlock(leaf)) {
            if (leaf.isRoot) {
                writeNode(leaf.copy(btreeInfo = info))
                return leaf.paddr
            }
            writeNode(leaf)
            // Persist updated root btree_info_t (and any modified parent separator)
            var dirtyParentIdx = path.lastIndex
            while (dirtyParentIdx >= 0) {
                val frame = path[dirtyParentIdx]
                val nodeToWrite = if (dirtyParentIdx == 0) frame.node.copy(btreeInfo = info) else frame.node
                if (!fitsInBlock(nodeToWrite)) {
                    return handleOverflowUpward(path, dirtyParentIdx, info)
                }
                writeNode(nodeToWrite)
                dirtyParentIdx--
            }
            return rootPaddr
        }

        // Leaf overflowed -> split leaf and propagate upward
        return splitAndPropagate(leaf, path, info)
    }

    /**
     * Deletes every key in the B-tree matching [predicate] within the key range of [searchKey]
     * (all keys where `compareKeys` matches or within the same object prefix).
     * Returns `(deletedCount, newRootPaddr)`.
     */
    @Throws(IOException::class)
    fun deleteExact(rootPaddr: Long, targetKey: ByteArray): Pair<Boolean, Long> {
        val path = mutableListOf<PathFrame>()
        var curPaddr = rootPaddr
        var rootFixedKeySize = 0
        var rootFixedValSize = 0
        var rootInfo: ByteArray? = null

        var leaf: ParsedNode
        while (true) {
            val node = parseNode(curPaddr, rootFixedKeySize, rootFixedValSize)
                ?: throw IOException("APFS B-tree düğümü okunamadı (paddr=$curPaddr).")
            if (node.isRoot && node.btreeInfo != null) {
                rootInfo = node.btreeInfo.copyOf()
                rootFixedKeySize = node.fixedKeySize
                rootFixedValSize = node.fixedValSize
            }
            if (node.isLeaf) {
                leaf = node
                break
            }
            if (node.entries.isEmpty()) return false to rootPaddr
            val childIdx = findChildIndexForKey(node.entries, targetKey)
            val childPaddr = resolveChildRef(node.entries[childIdx].value)
                ?: return false to rootPaddr
            path.add(PathFrame(node, childIdx))
            curPaddr = childPaddr
        }

        val removeIdx = leaf.entries.indexOfFirst { compareKeys(it.key, targetKey) == 0 }
        if (removeIdx < 0) return false to rootPaddr

        val info = rootInfo ?: ByteArray(40)
        leaf.entries.removeAt(removeIdx)
        adjustKeyCount(info, -1L)

        if (leaf.isRoot) {
            writeNode(leaf.copy(btreeInfo = info))
            return true to leaf.paddr
        }

        if (leaf.entries.isNotEmpty()) {
            writeNode(leaf)
            // If first key of leaf changed, update parent separator key
            if (removeIdx == 0 && path.isNotEmpty()) {
                val parent = path.last().node
                val cIdx = path.last().childIndex
                if (cIdx in parent.entries.indices) {
                    parent.entries[cIdx] = KvEntry(leaf.entries.first().key, parent.entries[cIdx].value)
                }
            }
            // Write parent chain (and root with updated btree_info_t)
            for (i in path.lastIndex downTo 0) {
                val frame = path[i]
                val nodeToWrite = if (i == 0) frame.node.copy(btreeInfo = info) else frame.node
                if (!fitsInBlock(nodeToWrite)) {
                    val newRoot = handleOverflowUpward(path, i, info)
                    return true to newRoot
                }
                writeNode(nodeToWrite)
            }
            return true to rootPaddr
        }

        // Non-root leaf became empty -> remove it from parent and free its block
        freeNode(leaf.paddr, leaf.oid)
        adjustNodeCount(info, -1L)
        var levelIdx = path.lastIndex
        var removeChildAt = path[levelIdx].childIndex

        while (levelIdx >= 0) {
            val parent = path[levelIdx].node
            parent.entries.removeAt(removeChildAt)
            if (parent.isRoot) {
                writeNode(parent.copy(btreeInfo = info))
                return true to parent.paddr
            }
            if (parent.entries.isNotEmpty()) {
                writeNode(parent)
                if (removeChildAt == 0 && levelIdx > 0) {
                    val grandParent = path[levelIdx - 1].node
                    val pIdx = path[levelIdx - 1].childIndex
                    grandParent.entries[pIdx] = KvEntry(parent.entries.first().key, grandParent.entries[pIdx].value)
                }
                for (i in (levelIdx - 1) downTo 0) {
                    val f = path[i]
                    writeNode(if (i == 0) f.node.copy(btreeInfo = info) else f.node)
                }
                return true to rootPaddr
            } else {
                freeNode(parent.paddr, parent.oid)
                adjustNodeCount(info, -1L)
                levelIdx--
                if (levelIdx >= 0) {
                    removeChildAt = path[levelIdx].childIndex
                }
            }
        }
        return true to rootPaddr
    }

    private fun handleOverflowUpward(
        path: List<PathFrame>,
        overflowIndex: Int,
        info: ByteArray
    ): Long {
        val overflowing = path[overflowIndex].node
        val upperPath = path.subList(0, overflowIndex)
        return splitAndPropagate(overflowing, upperPath, info)
    }

    private fun splitAndPropagate(
        node: ParsedNode,
        parentPath: List<PathFrame>,
        info: ByteArray
    ): Long {
        val splitIdx = (node.entries.size / 2).coerceAtLeast(1)
        val leftEntries = node.entries.subList(0, splitIdx).toMutableList()
        val rightEntries = node.entries.subList(splitIdx, node.entries.size).toMutableList()

        val (rightPaddr, rightOid) = allocateNewNode(node.level)
        adjustNodeCount(info, +1L)

        val nonRootFlags = node.flags and BTNODE_ROOT.inv()
        val leftNode = node.copy(objType = defaultNodeType, flags = nonRootFlags, entries = leftEntries, btreeInfo = null)
        val rightNode = node.copy(
            paddr = rightPaddr,
            oid = rightOid,
            objType = defaultNodeType,
            flags = nonRootFlags,
            entries = rightEntries,
            btreeInfo = null
        )

        if (parentPath.isEmpty()) {
            // Root itself split! Keep root's OID/paddr as the NEW internal root, and move left half
            // to a newly allocated child block so external pointers (APSB/OMAP) to root remain valid!
            val (leftPaddr, leftOid) = allocateNewNode(node.level)
            adjustNodeCount(info, +1L)

            val movedLeft = leftNode.copy(paddr = leftPaddr, oid = leftOid)
            writeNode(movedLeft)
            writeNode(rightNode)

            val newRootEntries = mutableListOf(
                KvEntry(movedLeft.entries.first().key, encodeChildRef(leftPaddr, leftOid)),
                KvEntry(rightNode.entries.first().key, encodeChildRef(rightPaddr, rightOid))
            )
            val newRootFlags = (node.flags and BTNODE_LEAF.inv()) or BTNODE_ROOT
            val newRoot = node.copy(
                flags = newRootFlags,
                level = node.level + 1,
                entries = newRootEntries,
                btreeInfo = info
            )
            writeNode(newRoot)
            return newRoot.paddr
        }

        // Write left in-place and right to new block
        writeNode(leftNode)
        writeNode(rightNode)

        val parentFrame = parentPath.last()
        val parent = parentFrame.node
        val insertPos = (parentFrame.childIndex + 1).coerceAtMost(parent.entries.size)
        // Update left separator in case left's first key changed
        if (parentFrame.childIndex in parent.entries.indices) {
            parent.entries[parentFrame.childIndex] = KvEntry(
                leftNode.entries.first().key,
                parent.entries[parentFrame.childIndex].value
            )
        }
        parent.entries.add(
            insertPos,
            KvEntry(rightNode.entries.first().key, encodeChildRef(rightPaddr, rightOid))
        )

        val remainingPath = parentPath.subList(0, parentPath.lastIndex)
        if (!fitsInBlock(parent)) {
            return splitAndPropagate(parent, remainingPath, info)
        }

        // Write parent and ancestors up to root with updated btree_info_t
        if (remainingPath.isEmpty()) {
            writeNode(parent.copy(btreeInfo = info))
            return parent.paddr
        }
        writeNode(parent)
        for (i in remainingPath.lastIndex downTo 0) {
            val f = remainingPath[i]
            writeNode(if (i == 0) f.node.copy(btreeInfo = info) else f.node)
        }
        return remainingPath.first().node.paddr
    }

    private fun findChildIndexForKey(entries: List<KvEntry>, key: ByteArray): Int {
        var chosen = 0
        for (i in entries.indices) {
            if (compareKeys(entries[i].key, key) <= 0) {
                chosen = i
            } else {
                break
            }
        }
        return chosen
    }

    private fun fitsInBlock(node: ParsedNode): Boolean {
        val tocEntrySize = if (node.isFixedKv) 4 else 8
        val tocBytes = node.entries.size * tocEntrySize
        val keysBytes = node.entries.sumOf { it.key.size }
        val valsBytes = node.entries.sumOf { it.value.size }
        val footerBytes = if (node.isRoot) 40 else 0
        val usable = blockSize - 56 - footerBytes
        return tocBytes + keysBytes + valsBytes <= usable
    }

    fun parseNode(
        paddr: Long,
        inheritedFixedKeySize: Int = 0,
        inheritedFixedValSize: Int = 0
    ): ParsedNode? {
        val block = readNodeBlock(paddr)
        if (block.size < blockSize) return null
        val oid = DiskCryptoEngine.readLeLong(block, 8)
        val xid = DiskCryptoEngine.readLeLong(block, 16)
        val objType = DiskCryptoEngine.readLeInt(block, 24)
        val objSubtype = DiskCryptoEngine.readLeInt(block, 28)
        val flags = DiskCryptoEngine.readLeUShort(block, 32)
        val level = DiskCryptoEngine.readLeUShort(block, 34)
        val nKeys = DiskCryptoEngine.readLeInt(block, 36)
        val tocOff = DiskCryptoEngine.readLeUShort(block, 40)
        val tocLen = DiskCryptoEngine.readLeUShort(block, 42)
        val isRoot = (flags and BTNODE_ROOT) != 0
        val isLeaf = (flags and BTNODE_LEAF) != 0
        val fixedKv = (flags and BTNODE_FIXED_KV_SIZE) != 0

        val btreeInfo = if (isRoot) block.copyOfRange(blockSize - 40, blockSize) else null
        val fixedKeySize = if (fixedKv) {
            val fromInfo = btreeInfo?.let { DiskCryptoEngine.readLeInt(it, 8) } ?: 0
            when {
                fromInfo > 0 -> fromInfo
                inheritedFixedKeySize > 0 -> inheritedFixedKeySize
                else -> 16
            }
        } else 0
        val fixedValSize = if (fixedKv) {
            val fromInfo = btreeInfo?.let { DiskCryptoEngine.readLeInt(it, 12) } ?: 0
            when {
                !isLeaf -> 8
                fromInfo > 0 -> fromInfo
                inheritedFixedValSize > 0 -> inheritedFixedValSize
                else -> 16
            }
        } else 0

        val tocStart = 56 + tocOff
        val keyAreaStart = tocStart + tocLen
        val valAreaEnd = if (isRoot) blockSize - 40 else blockSize

        val entries = ArrayList<KvEntry>(nKeys.coerceIn(0, 512))
        for (i in 0 until nKeys) {
            if (fixedKv) {
                val eOff = tocStart + i * 4
                if (eOff + 4 > block.size) break
                val kOff = DiskCryptoEngine.readLeUShort(block, eOff)
                val vOff = DiskCryptoEngine.readLeUShort(block, eOff + 2)
                val kStart = keyAreaStart + kOff
                val vStart = valAreaEnd - vOff
                if (kStart + fixedKeySize > block.size || vStart < 0 || vStart + fixedValSize > block.size) continue
                entries.add(
                    KvEntry(
                        key = block.copyOfRange(kStart, kStart + fixedKeySize),
                        value = block.copyOfRange(vStart, vStart + fixedValSize)
                    )
                )
            } else {
                val eOff = tocStart + i * 8
                if (eOff + 8 > block.size) break
                val kOff = DiskCryptoEngine.readLeUShort(block, eOff)
                val kLen = DiskCryptoEngine.readLeUShort(block, eOff + 2)
                val vOff = DiskCryptoEngine.readLeUShort(block, eOff + 4)
                val vLen = DiskCryptoEngine.readLeUShort(block, eOff + 6)
                val kStart = keyAreaStart + kOff
                val vStart = valAreaEnd - vOff
                if (kStart + kLen > block.size || vStart < 0 || vStart + vLen > block.size) continue
                entries.add(
                    KvEntry(
                        key = block.copyOfRange(kStart, kStart + kLen),
                        value = block.copyOfRange(vStart, vStart + vLen)
                    )
                )
            }
        }
        return ParsedNode(
            paddr = paddr,
            oid = oid,
            xid = xid,
            objType = objType,
            objSubtype = objSubtype,
            flags = flags,
            level = level,
            fixedKeySize = fixedKeySize,
            fixedValSize = fixedValSize,
            entries = entries,
            btreeInfo = btreeInfo
        )
    }

    private fun writeNode(node: ParsedNode) {
        val block = ByteArray(blockSize)
        val objType = if (node.objType != 0) node.objType else defaultNodeType
        val objSubtype = if (node.objSubtype != 0) node.objSubtype else defaultNodeSubtype

        // obj_phys_t (cksum computed at end)
        DiskCryptoEngine.writeLeLong(block, 8, node.oid)
        DiskCryptoEngine.writeLeLong(block, 16, node.xid)
        DiskCryptoEngine.writeLeInt(block, 24, objType)
        DiskCryptoEngine.writeLeInt(block, 28, objSubtype)

        val tocEntrySize = if (node.isFixedKv) 4 else 8
        val tocLen = node.entries.size * tocEntrySize
        val tocStart = 56
        val keyAreaStart = tocStart + tocLen
        val valAreaEnd = if (node.isRoot) blockSize - 40 else blockSize

        var keyCursor = 0
        var valCursor = 0

        for (i in node.entries.indices) {
            val kv = node.entries[i]
            val kStart = keyAreaStart + keyCursor
            val vOff = valCursor + kv.value.size
            val vStart = valAreaEnd - vOff
            if (kStart + kv.key.size > vStart) {
                throw IOException("APFS B-tree düğümü taşması (entries=${node.entries.size}).")
            }
            System.arraycopy(kv.key, 0, block, kStart, kv.key.size)
            System.arraycopy(kv.value, 0, block, vStart, kv.value.size)

            if (node.isFixedKv) {
                val eOff = tocStart + i * 4
                DiskCryptoEngine.writeLeUShort(block, eOff, keyCursor)
                DiskCryptoEngine.writeLeUShort(block, eOff + 2, vOff)
            } else {
                val eOff = tocStart + i * 8
                DiskCryptoEngine.writeLeUShort(block, eOff, keyCursor)
                DiskCryptoEngine.writeLeUShort(block, eOff + 2, kv.key.size)
                DiskCryptoEngine.writeLeUShort(block, eOff + 4, vOff)
                DiskCryptoEngine.writeLeUShort(block, eOff + 6, kv.value.size)
            }
            keyCursor += kv.key.size
            valCursor = vOff
        }

        val freeSpaceOff = keyCursor
        val freeSpaceLen = (valAreaEnd - valCursor) - (keyAreaStart + keyCursor)

        // btree_node_phys_t header
        DiskCryptoEngine.writeLeUShort(block, 32, node.flags)
        DiskCryptoEngine.writeLeUShort(block, 34, node.level)
        DiskCryptoEngine.writeLeInt(block, 36, node.entries.size)
        DiskCryptoEngine.writeLeUShort(block, 40, 0) // btn_table_space.off = 0
        DiskCryptoEngine.writeLeUShort(block, 42, tocLen)
        DiskCryptoEngine.writeLeUShort(block, 44, freeSpaceOff)
        DiskCryptoEngine.writeLeUShort(block, 46, freeSpaceLen.coerceAtLeast(0))
        DiskCryptoEngine.writeLeUShort(block, 48, 0xFFFF) // btn_key_free_list.off = BTOFF_INVALID
        DiskCryptoEngine.writeLeUShort(block, 50, 0)
        DiskCryptoEngine.writeLeUShort(block, 52, 0xFFFF) // btn_val_free_list.off = BTOFF_INVALID
        DiskCryptoEngine.writeLeUShort(block, 54, 0)

        if (node.isRoot && node.btreeInfo != null && node.btreeInfo.size == 40) {
            System.arraycopy(node.btreeInfo, 0, block, blockSize - 40, 40)
        }

        val cksum = DiskCryptoEngine.computeApfsFletcher64(block)
        DiskCryptoEngine.writeLeLong(block, 0, cksum)
        writeNodeBlock(node.paddr, block)
    }

    private fun adjustKeyCount(info: ByteArray, delta: Long) {
        val cur = DiskCryptoEngine.readLeLong(info, 24)
        DiskCryptoEngine.writeLeLong(info, 24, (cur + delta).coerceAtLeast(0L))
    }

    private fun adjustNodeCount(info: ByteArray, delta: Long) {
        val cur = DiskCryptoEngine.readLeLong(info, 32)
        DiskCryptoEngine.writeLeLong(info, 32, (cur + delta).coerceAtLeast(1L))
    }

    private fun updateLongestMetrics(info: ByteArray, keyLen: Int, valLen: Int) {
        val maxK = DiskCryptoEngine.readLeInt(info, 16)
        if (keyLen > maxK) DiskCryptoEngine.writeLeInt(info, 16, keyLen)
        val maxV = DiskCryptoEngine.readLeInt(info, 20)
        if (valLen > maxV) DiskCryptoEngine.writeLeInt(info, 20, valLen)
    }

    companion object {
        const val BTNODE_ROOT = 0x0001
        const val BTNODE_LEAF = 0x0002
        const val BTNODE_FIXED_KV_SIZE = 0x0004

        private val CRC32C_TABLE = IntArray(256).apply {
            for (i in 0 until 256) {
                var c = i
                repeat(8) {
                    c = if ((c and 1) != 0) {
                        (c ushr 1) xor 0x82F63B78.toInt()
                    } else {
                        c ushr 1
                    }
                }
                this[i] = c
            }
        }

        /**
         * Computes the Apple APFS 22-bit filename hash for `j_drec_hashed_key_t`:
         * Unicode NFD normalization (+ case-folding when [caseInsensitive] is true) -> UTF-32LE
         * code points -> CRC32C (Castagnoli, init `0xFFFFFFFF`, no final complement) masked to 22 bits.
         */
        fun computeApfsDirRecHash(name: String, caseInsensitive: Boolean): Int {
            val normalized = Normalizer.normalize(name, Normalizer.Form.NFD)
            val folded = if (caseInsensitive) normalized.lowercase(Locale.ROOT) else normalized
            var crc = -1 // 0xFFFFFFFF
            var i = 0
            while (i < folded.length) {
                val cp = folded.codePointAt(i)
                i += Character.charCount(cp)
                crc = crc32cStep(crc, cp and 0xFF)
                crc = crc32cStep(crc, (cp ushr 8) and 0xFF)
                crc = crc32cStep(crc, (cp ushr 16) and 0xFF)
                crc = crc32cStep(crc, (cp ushr 24) and 0xFF)
            }
            return crc and 0x003FFFFF
        }

        private fun crc32cStep(crc: Int, b: Int): Int {
            return (crc ushr 8) xor CRC32C_TABLE[(crc xor b) and 0xFF]
        }

        /**
         * Builds either a `j_drec_hashed_key_t` (when [useHashed] is true) or `j_drec_key_t`
         * for directory record B-tree entries.
         */
        fun buildDirRecKey(
            parentInode: Long,
            name: String,
            useHashed: Boolean,
            caseInsensitive: Boolean
        ): ByteArray {
            val utf8 = name.toByteArray(StandardCharsets.UTF_8)
            val lenWithNull = utf8.size + 1
            val header = (9L shl 60) or (parentInode and 0x0FFFFFFFFFFFFFFFL) // APFS_TYPE_DIR_REC = 9
            return if (useHashed) {
                val hash = computeApfsDirRecHash(name, caseInsensitive)
                val lenAndHash = (lenWithNull and 0x3FF) or (hash shl 10)
                ByteArray(12 + lenWithNull).also { buf ->
                    DiskCryptoEngine.writeLeLong(buf, 0, header)
                    DiskCryptoEngine.writeLeInt(buf, 8, lenAndHash)
                    System.arraycopy(utf8, 0, buf, 12, utf8.size)
                    buf[12 + utf8.size] = 0
                }
            } else {
                ByteArray(10 + lenWithNull).also { buf ->
                    DiskCryptoEngine.writeLeLong(buf, 0, header)
                    DiskCryptoEngine.writeLeUShort(buf, 8, lenWithNull)
                    System.arraycopy(utf8, 0, buf, 10, utf8.size)
                    buf[10 + utf8.size] = 0
                }
            }
        }

        /**
         * Official APFS FS Root B-tree key comparator.
         */
        fun compareFsTreeKeys(a: ByteArray, b: ByteArray, useHashedDirRecs: Boolean): Int {
            if (a.size < 8 || b.size < 8) return compareBytesUnsigned(a, b)
            val hdrA = DiskCryptoEngine.readLeLong(a, 0)
            val hdrB = DiskCryptoEngine.readLeLong(b, 0)
            val idA = hdrA and 0x0FFFFFFFFFFFFFFFL
            val idB = hdrB and 0x0FFFFFFFFFFFFFFFL
            val cmpId = java.lang.Long.compareUnsigned(idA, idB)
            if (cmpId != 0) return cmpId

            val typeA = ((hdrA ushr 60) and 0x0FL).toInt()
            val typeB = ((hdrB ushr 60) and 0x0FL).toInt()
            if (typeA != typeB) return typeA.compareTo(typeB)

            return when (typeA) {
                8 -> { // APFS_TYPE_FILE_EXTENT: compare 64-bit logical_addr
                    val offA = if (a.size >= 16) DiskCryptoEngine.readLeLong(a, 8) else 0L
                    val offB = if (b.size >= 16) DiskCryptoEngine.readLeLong(b, 8) else 0L
                    java.lang.Long.compareUnsigned(offA, offB)
                }
                9 -> { // APFS_TYPE_DIR_REC
                    if (useHashedDirRecs && a.size >= 12 && b.size >= 12) {
                        val hashA = (DiskCryptoEngine.readLeInt(a, 8) ushr 10) and 0x3FFFFF
                        val hashB = (DiskCryptoEngine.readLeInt(b, 8) ushr 10) and 0x3FFFFF
                        if (hashA != hashB) return hashA.compareTo(hashB)
                        compareBytesUnsigned(a, b, start = 12)
                    } else {
                        compareBytesUnsigned(a, b, start = 10)
                    }
                }
                4 -> { // APFS_TYPE_XATTR: compare xattr name after 2-byte len
                    compareBytesUnsigned(a, b, start = 10)
                }
                else -> compareBytesUnsigned(a, b, start = 8)
            }
        }

        /**
         * Official APFS Object Map B-tree key comparator (`omap_key_t`: ok_oid, ok_xid).
         */
        fun compareOmapKeys(a: ByteArray, b: ByteArray): Int {
            if (a.size < 16 || b.size < 16) return compareBytesUnsigned(a, b)
            val oidCmp = java.lang.Long.compareUnsigned(
                DiskCryptoEngine.readLeLong(a, 0),
                DiskCryptoEngine.readLeLong(b, 0)
            )
            if (oidCmp != 0) return oidCmp
            return java.lang.Long.compareUnsigned(
                DiskCryptoEngine.readLeLong(a, 8),
                DiskCryptoEngine.readLeLong(b, 8)
            )
        }

        /**
         * Official APFS ExtentRef B-tree key comparator (`j_phys_ext_key_t`: physBlock | type<<60).
         */
        fun compareExtRefKeys(a: ByteArray, b: ByteArray): Int {
            if (a.size < 8 || b.size < 8) return compareBytesUnsigned(a, b)
            val hdrA = DiskCryptoEngine.readLeLong(a, 0)
            val hdrB = DiskCryptoEngine.readLeLong(b, 0)
            val cmpAddr = java.lang.Long.compareUnsigned(
                hdrA and 0x0FFFFFFFFFFFFFFFL,
                hdrB and 0x0FFFFFFFFFFFFFFFL
            )
            if (cmpAddr != 0) return cmpAddr
            val typeA = ((hdrA ushr 60) and 0x0FL).toInt()
            val typeB = ((hdrB ushr 60) and 0x0FL).toInt()
            return typeA.compareTo(typeB)
        }

        private fun compareBytesUnsigned(a: ByteArray, b: ByteArray, start: Int = 0): Int {
            val minLen = minOf(a.size, b.size)
            for (i in start until minLen) {
                val ba = a[i].toInt() and 0xFF
                val bb = b[i].toInt() and 0xFF
                if (ba != bb) return ba - bb
            }
            return a.size - b.size
        }
    }
}
