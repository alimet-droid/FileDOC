package com.example.data.sources.usb

import java.io.Closeable
import java.io.IOException

/**
 * Unified directory entry produced by direct USB Host filesystem drivers
 * (APFS Unencrypted/Encrypted, BitLocker To Go, exFAT, FAT32, NTFS).
 */
data class VirtualUsbEntry(
    val id: String,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val modifiedEpochMs: Long,
    val parentId: String
)

/**
 * Random-access file handle backed by direct USB sectors (with transparent on-the-fly
 * AES-XTS / AES-CBC decryption for APFS Encrypted and BitLocker volumes).
 */
interface VirtualUsbFileHandle : Closeable {
    val sizeBytes: Long

    @Throws(IOException::class)
    fun readAt(offset: Long, dst: ByteArray, dstOffset: Int, length: Int): Int
}

/**
 * Unified filesystem abstraction mounted in memory over a USB Host [BlockDevice].
 * Supports full read/write operations on exFAT and FAT32 volumes (including BitLocker To Go),
 * and safe read-only access on journaled/B-tree volumes (NTFS, APFS).
 */
interface VirtualUsbFileSystem : Closeable {
    val volumeName: String
    val formatLabel: String
    val rootDirectoryId: String
    val isWritable: Boolean get() = false

    @Throws(IOException::class)
    fun listDirectory(directoryId: String): List<VirtualUsbEntry>

    @Throws(IOException::class)
    fun openFile(entryId: String): VirtualUsbFileHandle

    @Throws(IOException::class)
    fun createFile(parentDirId: String, name: String, data: ByteArray): VirtualUsbEntry {
        throw IOException("$formatLabel dosya sistemi şu anda salt okunurdur.")
    }

    @Throws(IOException::class)
    fun createDirectory(parentDirId: String, name: String): VirtualUsbEntry {
        throw IOException("$formatLabel dosya sistemi şu anda salt okunurdur.")
    }

    @Throws(IOException::class)
    fun deleteEntry(parentDirId: String, entryId: String, name: String) {
        throw IOException("$formatLabel dosya sistemi şu anda salt okunurdur.")
    }

    @Throws(IOException::class)
    fun renameEntry(parentDirId: String, entryId: String, oldName: String, newName: String): VirtualUsbEntry {
        throw IOException("$formatLabel dosya sistemi şu anda salt okunurdur.")
    }

    @Throws(IOException::class)
    fun moveEntry(
        sourceParentDirId: String,
        entryId: String,
        name: String,
        destParentDirId: String
    ): VirtualUsbEntry {
        throw IOException("$formatLabel dosya sistemi şu anda salt okunurdur.")
    }

    @Throws(IOException::class)
    fun updateFileContent(
        parentDirId: String,
        entryId: String,
        name: String,
        data: ByteArray
    ): VirtualUsbEntry {
        throw IOException("$formatLabel dosya sistemi şu anda salt okunurdur.")
    }
}
