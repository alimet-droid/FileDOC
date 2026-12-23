package com.example.data.sources

import com.example.data.model.MediaSourceConfig
import com.example.data.model.MediaSourceType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import kotlin.random.Random

class EncryptedFolderEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun createVault_encryptMultiChunkFile_hideFilename_lockUnlock_andDecrypt() = runBlocking {
        val engine = EncryptedFolderEngine()
        val parentDir = tempFolder.newFolder("internal_root")
        val location = engine.createLocalVault(
            parentDir = parentDir,
            vaultName = "Gizli_Belgeler",
            password = "StrongPassword123!"
        )

        val vaultDir = File(location.folderPathOrUri)
        assertTrue(engine.isLocalVaultDirectory(vaultDir))
        assertTrue(engine.isUnlocked(location.folderPathOrUri))

        // Multi-chunk payload (> 64KB chunk size to test chunked streaming AES-256-GCM)
        val originalPayload = Random(42).nextBytes(150_000)
        val record = engine.encryptStreamIntoVault(
            location = location,
            originalName = "GizliRapor2026.pdf",
            mimeType = "application/pdf",
            originalSizeBytes = originalPayload.size.toLong(),
            originalSourceId = MediaSourceConfig.LOCAL_DEVICE_ID,
            originalSourceType = MediaSourceType.LOCAL_DEVICE_STORAGE,
            originalParentPath = parentDir.absolutePath,
            originalFullPath = File(parentDir, "GizliRapor2026.pdf").absolutePath,
            inputStream = ByteArrayInputStream(originalPayload)
        )

        // Verify plaintext filename is NOT visible on disk inside the vault directory
        val diskNames = vaultDir.listFiles()?.map { it.name }.orEmpty()
        assertFalse(diskNames.any { it.contains("GizliRapor2026") })
        assertTrue(diskNames.contains("${record.entryId}.ddenc"))

        // Lock vault and ensure wrong password is rejected
        engine.lockVault(location.folderPathOrUri)
        assertFalse(engine.isUnlocked(location.folderPathOrUri))

        try {
            engine.unlockVault(location, "WrongPassword999")
            fail("Expected VaultWrongPasswordException for wrong password")
        } catch (_: VaultWrongPasswordException) {
            // Expected
        }

        // Unlock with correct password and verify entries + full byte-for-byte decryption
        val (manifest, entries) = engine.unlockVault(location, "StrongPassword123!")
        assertEquals("Gizli_Belgeler", manifest.name)
        assertEquals(1, entries.size)
        assertEquals("GizliRapor2026.pdf", entries.first().originalName)

        val restoredFile = File(tempFolder.newFolder("restore_target"), "GizliRapor2026.pdf")
        engine.decryptEntryToFile(location, entries.first(), restoredFile)
        assertArrayEquals(originalPayload, restoredFile.readBytes())

        // Delete entry and confirm vault becomes empty
        val remaining = engine.deleteEntry(location, entries.first().entryId)
        assertTrue(remaining.isEmpty())
        assertFalse(File(vaultDir, "${record.entryId}.ddenc").exists())
    }

    @Test
    fun discoverLocalVaults_findsVaultsAcrossInternalAndUsbRoots() = runBlocking {
        val engine = EncryptedFolderEngine()
        val internalRoot = tempFolder.newFolder("internal")
        val usbRoot = tempFolder.newFolder("usb_drive")

        val v1 = engine.createLocalVault(internalRoot, "Kasa_Dahili", "pass1234", storageLabel = "Dahili Depolama")
        val v2 = engine.createLocalVault(usbRoot, "Kasa_USB", "pass5678", storageLabel = "USB Bellek")

        val discovered = engine.discoverLocalVaults(
            roots = listOf(
                Triple(internalRoot, MediaSourceConfig.LOCAL_DEVICE_ID, "Dahili Depolama"),
                Triple(usbRoot, MediaSourceConfig.LOCAL_DEVICE_ID, "USB Bellek")
            )
        )

        assertEquals(2, discovered.size)
        assertTrue(discovered.any { it.id == v1.id && it.name == "Kasa_Dahili" })
        assertTrue(discovered.any { it.id == v2.id && it.name == "Kasa_USB" })
    }

    @Test
    fun buildVaultKey_isDeterministicAndDistinctAcrossPaths() {
        val k1 = com.example.data.sources.usb.EncryptedDiskPasswordStore.buildVaultKey("/storage/emulated/0/Gizli_Kasa")
        val k1Trimmed = com.example.data.sources.usb.EncryptedDiskPasswordStore.buildVaultKey("  /storage/emulated/0/Gizli_Kasa  ")
        val k2 = com.example.data.sources.usb.EncryptedDiskPasswordStore.buildVaultKey("/storage/USB-1234/Gizli_Kasa")

        assertEquals(32, k1.length)
        assertEquals(k1, k1Trimmed)
        assertFalse(k1 == k2)
        assertTrue(k1.matches(Regex("^[0-9a-f]{32}$")))
    }

    @Test
    fun multipleVaultsAndNestedEncryptedSubfolders_createRenameMoveDeleteAndPersist() = runBlocking {
        val engine = EncryptedFolderEngine()
        val deviceRoot = tempFolder.newFolder("device_storage")
        val usbRoot = tempFolder.newFolder("usb_otg")

        // Create multiple independent vaults across Device and USB with distinct passwords
        val deviceVaultA = engine.createLocalVault(deviceRoot, "Kisisel_Kasa", "passA123", storageLabel = "Dahili Depolama")
        val deviceVaultB = engine.createLocalVault(deviceRoot, "Is_Belgeleri", "passB456", storageLabel = "Dahili Depolama")
        val usbVault = engine.createLocalVault(usbRoot, "USB_Yedek_Kasa", "passUsb789", storageLabel = "USB Bellek")

        val discovered = engine.discoverLocalVaults(
            roots = listOf(
                Triple(deviceRoot, MediaSourceConfig.LOCAL_DEVICE_ID, "Dahili Depolama"),
                Triple(usbRoot, MediaSourceConfig.LOCAL_DEVICE_ID, "USB Bellek")
            )
        )
        assertEquals(3, discovered.size)
        assertTrue(discovered.any { it.id == deviceVaultA.id })
        assertTrue(discovered.any { it.id == deviceVaultB.id })
        assertTrue(discovered.any { it.id == usbVault.id })

        // Create nested subfolders inside deviceVaultA: "Fotograflar" -> "Fotograflar/2026" and "Belgeler"
        val p1 = engine.createVaultSubfolder(deviceVaultA, parentPath = "", folderName = "Fotograflar")
        val f1 = p1.folders.first { it.fullPath == "Fotograflar" }
        val p2 = engine.createVaultSubfolder(deviceVaultA, parentPath = "Fotograflar", folderName = "2026")
        assertTrue(p2.folders.any { it.fullPath == "Fotograflar/2026" })
        val p3 = engine.createVaultSubfolder(deviceVaultA, parentPath = "", folderName = "Belgeler")
        assertTrue(p3.folders.any { it.fullPath == "Belgeler" })

        // Ensure multi-level chain creates missing ancestors automatically
        engine.ensureVaultSubpathChain(deviceVaultA, "Arsiv/Projeler/Gizli")

        // Encrypt a file into nested subfolder "Fotograflar/2026" while keeping its original file path metadata
        val samplePayload = "Gizli not icerigi 2026".toByteArray()
        val originalSourceFile = File(deviceRoot, "tatil.txt").apply { writeBytes(samplePayload) }
        val entry = engine.encryptStreamIntoVault(
            location = deviceVaultA,
            originalName = "tatil.txt",
            mimeType = "text/plain",
            originalSizeBytes = samplePayload.size.toLong(),
            originalSourceId = MediaSourceConfig.LOCAL_DEVICE_ID,
            originalSourceType = MediaSourceType.LOCAL_DEVICE_STORAGE,
            originalParentPath = deviceRoot.absolutePath,
            originalFullPath = originalSourceFile.absolutePath,
            vaultSubpath = "Fotograflar/2026",
            inputStream = ByteArrayInputStream(samplePayload)
        )
        assertEquals("Fotograflar/2026", entry.vaultSubpath)
        // Original file remains untouched unless caller explicitly deletes it
        assertTrue(originalSourceFile.isFile)

        // Verify subfolder names are NOT leaked in plaintext on disk
        val vaultDiskNames = File(deviceVaultA.folderPathOrUri).listFiles()?.map { it.name }.orEmpty()
        assertFalse(vaultDiskNames.any { it.contains("Fotograflar") || it.contains("2026") || it.contains("tatil") })

        // Rename parent folder "Fotograflar" -> "Medya" and verify descendant folder & entry paths update
        val renamedSnap = engine.renameVaultSubfolder(deviceVaultA, f1.folderId, "Medya")
        assertTrue(renamedSnap.folders.any { it.fullPath == "Medya" })
        assertTrue(renamedSnap.folders.any { it.fullPath == "Medya/2026" })
        assertEquals("Medya/2026", renamedSnap.entries.first { it.entryId == entry.entryId }.vaultSubpath)

        // Move entry to "Belgeler"
        val movedSnap = engine.moveEntriesToSubfolder(deviceVaultA, setOf(entry.entryId), "Belgeler")
        assertEquals("Belgeler", movedSnap.entries.first { it.entryId == entry.entryId }.vaultSubpath)

        // Lock and re-unlock vault; verify folders and entry subpath persist inside encrypted index
        engine.lockVault(deviceVaultA.folderPathOrUri)
        val unlockedSnap = engine.unlockVaultSnapshot(deviceVaultA, "passA123")
        assertTrue(unlockedSnap.folders.any { it.fullPath == "Medya/2026" })
        assertTrue(unlockedSnap.folders.any { it.fullPath == "Arsiv/Projeler/Gizli" })
        assertEquals("Belgeler", unlockedSnap.entries.first { it.entryId == entry.entryId }.vaultSubpath)

        // Decrypt to a custom destination folder and verify byte-for-byte match
        val customRestoreDir = tempFolder.newFolder("custom_restore_dir")
        val customRestored = File(customRestoreDir, "tatil.txt")
        engine.decryptEntryToFile(deviceVaultA, unlockedSnap.entries.first(), customRestored)
        assertArrayEquals(samplePayload, customRestored.readBytes())

        // Delete "Belgeler" subfolder and verify both folder and nested encrypted .ddenc file are removed
        val afterDeleteSnap = engine.deleteVaultSubfolder(deviceVaultA, "Belgeler")
        assertFalse(afterDeleteSnap.folders.any { it.fullPath == "Belgeler" })
        assertTrue(afterDeleteSnap.entries.isEmpty())
        assertFalse(File(deviceVaultA.folderPathOrUri, "${entry.entryId}.ddenc").exists())
    }
}
