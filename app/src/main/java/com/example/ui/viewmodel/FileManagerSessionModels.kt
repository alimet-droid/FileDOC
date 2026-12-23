package com.example.ui.viewmodel

import com.example.data.model.FileManagerItem
import com.example.data.model.MediaSourceType
import com.example.data.sources.ArchiveCompressionLevel
import com.example.data.sources.ArchiveFormat
import com.example.data.sources.ArchiveInspectionResult
import com.example.data.sources.VaultEntryRecord
import com.example.data.sources.VaultLocation
import java.io.File

/**
 * UI state for the in-app Archive Manager screen (ZIP, RAR, TAR, TAR.GZ, GZ).
 */
data class ArchiveViewerSessionState(
    val archiveItem: FileManagerItem,
    val localArchiveFile: File? = null,
    val isDirectLocalFile: Boolean = false,
    val inspection: ArchiveInspectionResult? = null,
    val currentSubpath: String = "",
    val selectedEntryPaths: Set<String> = emptySet(),
    val password: String? = null,
    val needsPasswordPrompt: Boolean = false,
    val isLoading: Boolean = true,
    val isWorking: Boolean = false,
    val errorMessage: String? = null,
    val statusMessage: String? = null
) {
    val canModifyArchive: Boolean
        get() = inspection?.isModifiable == true && !archiveItem.isReadOnly
}

/**
 * Represents a storage destination (Device Internal Storage, current folder, mounted USB volume,
 * or SAF USB source) where a new Encrypted Folder (Vault) can be created.
 */
data class VaultStorageTarget(
    val id: String,
    val label: String,
    val subtitle: String,
    val sourceId: String,
    val sourceType: MediaSourceType,
    val parentPathOrUri: String,
    val isUsb: Boolean = false
)

/**
 * Prompts the user to decide whether original files should be deleted or kept after encryption.
 */
data class PendingVaultEncryptionConfirmState(
    val location: VaultLocation,
    val items: List<FileManagerItem>,
    val targetSubpath: String = ""
)

/**
 * Prompts the user for the vault password before opening a locked Encrypted Folder
 * or encrypting selected files into a locked Encrypted Folder.
 */
data class VaultUnlockPromptState(
    val location: VaultLocation,
    val vaultKey: String = "",
    val hasSavedPassword: Boolean = false,
    val biometricAvailable: Boolean = false,
    val pendingItemsToEncrypt: List<FileManagerItem> = emptyList(),
    val pendingDeleteOriginals: Boolean = false,
    val pendingTargetSubpath: String = "",
    val isUnlocking: Boolean = false,
    val errorMessage: String? = null
)

data class VaultThumbInfo(
    val localFilePath: String? = null,
    val durationMillis: Long? = null,
    val textSnippet: String? = null
)

enum class VaultMediaFilter {
    ALL,
    IMAGES,
    VIDEOS,
    FILES
}

/**
 * Prompts the user to pick an existing Encrypted Folder (or create a new one) when
 * encrypting files into an encrypted vault from anywhere in the File Manager.
 */
data class MoveToVaultPickerState(
    val itemsToEncrypt: List<FileManagerItem>,
    val discoveredVaults: List<VaultLocation> = emptyList(),
    val isLoading: Boolean = true
)

/**
 * Options for creating a new archive (ZIP with optional AES-256 password or TAR.GZ).
 */
data class CreateArchiveOptions(
    val archiveName: String,
    val format: ArchiveFormat = ArchiveFormat.ZIP,
    val password: String? = null,
    val compressionLevel: ArchiveCompressionLevel = ArchiveCompressionLevel.NORMAL
)

/**
 * Reusable in-app Folder / File Picker dialog state (never launches Android's system file picker).
 * Supports Internal Storage, mounted removable USB drives, and SAF USB sources.
 */
enum class InAppPickerMode {
    PICK_FOLDER,
    PICK_FILES_MULTI
}

data class InAppPickerEntry(
    val pathOrUri: String,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long = 0L,
    val mimeType: String = ""
)

sealed interface InAppPickerAction {
    data class DecryptVaultEntriesToFolder(
        val entries: List<VaultEntryRecord>,
        val removeFromVault: Boolean
    ) : InAppPickerAction

    data class ExtractArchiveToFolder(
        val selectedEntryPaths: Set<String>?,
        val createSubfolder: Boolean
    ) : InAppPickerAction

    data class AddFilesToVault(
        val vaultLocation: VaultLocation,
        val targetSubpath: String = ""
    ) : InAppPickerAction

    data object AddFilesToActiveArchive : InAppPickerAction
}

data class InAppFolderPickerState(
    val mode: InAppPickerMode,
    val title: String,
    val confirmLabel: String,
    val currentDirPath: String,
    val rootPath: String,
    val rootLabel: String,
    val safSourceId: String? = null,
    val safBreadcrumbs: List<Pair<String, String>> = emptyList(),
    val directories: List<InAppPickerEntry> = emptyList(),
    val files: List<InAppPickerEntry> = emptyList(),
    val selectedFilePaths: Set<String> = emptySet(),
    val isLoading: Boolean = false,
    val action: InAppPickerAction
)
