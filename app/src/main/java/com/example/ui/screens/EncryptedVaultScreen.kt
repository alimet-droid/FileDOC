package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.EnhancedEncryption
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.R
import com.example.data.model.MediaFileClassifier
import com.example.data.sources.UnlockedVaultSession
import com.example.data.sources.VaultEntryRecord
import androidx.compose.material.icons.rounded.Fullscreen
import com.example.data.sources.VaultFolderRecord
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.CinemaAmber
import com.example.ui.theme.CinemaAmberContainer
import com.example.ui.theme.CloudCyan
import com.example.ui.theme.LocalDriveCineDimens
import com.example.ui.theme.ObsidianBase
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.ObsidianSurfaceElevated
import com.example.ui.theme.ObsidianSurfaceHighest
import com.example.ui.theme.ReelCoral
import com.example.ui.util.FormatUtils
import com.example.ui.viewmodel.VaultMediaFilter
import com.example.ui.viewmodel.VaultThumbInfo
import java.io.File

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun EncryptedVaultScreen(
    session: UnlockedVaultSession,
    vaultThumbnails: Map<String, VaultThumbInfo>,
    isGalleryView: Boolean,
    gridColumns: Int,
    onToggleGalleryView: (Boolean) -> Unit,
    onChangeGridColumns: (Int) -> Unit,
    onRequestEntryThumbnail: (VaultEntryRecord) -> Unit,
    onNavigateToSubpath: (String) -> Unit,
    onCreateSubfolder: (name: String) -> Unit,
    onRenameSubfolder: (folderId: String, newName: String) -> Unit,
    onDeleteSubfolder: (folderFullPath: String) -> Unit,
    onMoveEntriesToSubfolder: (entryIds: Set<String>, targetSubpath: String) -> Unit,
    onAddFiles: () -> Unit,
    onDecryptToOriginal: (entries: List<VaultEntryRecord>, removeFromVault: Boolean) -> Unit,
    onDecryptToChosenFolder: (entries: List<VaultEntryRecord>, removeFromVault: Boolean) -> Unit,
    onPreviewEntry: (VaultEntryRecord) -> Unit,
    onDeleteEntries: (List<VaultEntryRecord>) -> Unit,
    onLockAndClose: () -> Unit,
    onClose: () -> Unit,
    onConsumeStatus: () -> Unit,
    autoFullscreenFolders: Boolean = true
) {
    val dimens = LocalDriveCineDimens.current
    val appStrings = LocalAppStrings.current
    val snackbarHostState = remember { SnackbarHostState() }
    var isVaultFullscreen by rememberSaveable { mutableStateOf(false) }
    var manuallyExitedVaultKey by remember { mutableStateOf<String?>(null) }
    var selectedIds by remember(session.location.folderPathOrUri, session.currentSubpath) {
        mutableStateOf(emptySet<String>())
    }
    var pendingDeleteEntries by remember { mutableStateOf<List<VaultEntryRecord>?>(null) }
    var pendingDecryptEntries by remember { mutableStateOf<List<VaultEntryRecord>?>(null) }
    var pendingMoveEntryIds by remember { mutableStateOf<Set<String>?>(null) }
    var showCreateSubfolderDialog by remember { mutableStateOf(false) }
    var renamingFolder by remember { mutableStateOf<VaultFolderRecord?>(null) }
    var deletingFolder by remember { mutableStateOf<VaultFolderRecord?>(null) }
    var activeFilter by rememberSaveable(session.location.folderPathOrUri, session.currentSubpath) {
        mutableStateOf(VaultMediaFilter.ALL)
    }

    val currentSubpath = session.currentSubpath
    val currentFolders = remember(session.folders, currentSubpath) {
        session.folders
            .filter { it.parentPath == currentSubpath }
            .sortedBy { it.name.lowercase() }
    }
    val currentEntries = remember(session.entries, currentSubpath) {
        session.entries.filter { it.vaultSubpath == currentSubpath }
    }

    val filteredEntries = remember(currentEntries, activeFilter) {
        when (activeFilter) {
            VaultMediaFilter.ALL -> currentEntries
            VaultMediaFilter.IMAGES -> currentEntries.filter {
                MediaFileClassifier.isImage(it.originalName, it.mimeType)
            }
            VaultMediaFilter.VIDEOS -> currentEntries.filter {
                MediaFileClassifier.isVideo(it.originalName, it.mimeType)
            }
            VaultMediaFilter.FILES -> currentEntries.filter {
                !MediaFileClassifier.isImage(it.originalName, it.mimeType) &&
                    !MediaFileClassifier.isVideo(it.originalName, it.mimeType)
            }
        }
    }

    val imageCount = remember(currentEntries) {
        currentEntries.count { MediaFileClassifier.isImage(it.originalName, it.mimeType) }
    }
    val videoCount = remember(currentEntries) {
        currentEntries.count { MediaFileClassifier.isVideo(it.originalName, it.mimeType) }
    }
    val otherCount = remember(currentEntries, imageCount, videoCount) {
        (currentEntries.size - imageCount - videoCount).coerceAtLeast(0)
    }

    val isSelecting = selectedIds.isNotEmpty()
    val selectedEntries = remember(currentEntries, selectedIds) {
        currentEntries.filter { it.entryId in selectedIds }
    }
    val showFoldersInCurrentView = activeFilter == VaultMediaFilter.ALL

    fun entriesUnderFolder(folderFullPath: String): List<VaultEntryRecord> {
        return session.entries.filter {
            it.vaultSubpath == folderFullPath || it.vaultSubpath.startsWith("$folderFullPath/")
        }
    }

    fun childItemCountUnderFolder(folderFullPath: String): Int {
        val fileCount = session.entries.count {
            it.vaultSubpath == folderFullPath || it.vaultSubpath.startsWith("$folderFullPath/")
        }
        val subCount = session.folders.count {
            it.parentPath == folderFullPath || it.parentPath.startsWith("$folderFullPath/")
        }
        return fileCount + subCount
    }

    LaunchedEffect(currentEntries) {
        val validIds = currentEntries.map { it.entryId }.toSet()
        selectedIds = selectedIds.intersect(validIds)
    }

    LaunchedEffect(session.statusMessage) {
        val msg = session.statusMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            onConsumeStatus()
        }
    }

    val vaultDirKey = remember(session.location.folderPathOrUri, currentSubpath) {
        "${session.location.folderPathOrUri}|$currentSubpath"
    }

    LaunchedEffect(vaultDirKey) {
        if (manuallyExitedVaultKey != null && manuallyExitedVaultKey != vaultDirKey) {
            manuallyExitedVaultKey = null
        }
    }

    LaunchedEffect(vaultDirKey, autoFullscreenFolders, imageCount, videoCount, currentSubpath) {
        if (autoFullscreenFolders &&
            manuallyExitedVaultKey != vaultDirKey &&
            (currentSubpath.isNotBlank() || imageCount > 0 || videoCount > 0)
        ) {
            isVaultFullscreen = true
        }
    }

    val effectiveVaultFullscreen = isVaultFullscreen && !isSelecting
    ImmersiveSystemBarsEffect(fullscreen = effectiveVaultFullscreen)

    BackHandler {
        when {
            isSelecting -> selectedIds = emptySet()
            currentSubpath.isNotBlank() -> {
                val parent = currentSubpath.substringBeforeLast('/', missingDelimiterValue = "")
                onNavigateToSubpath(parent)
            }
            else -> onClose()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
    Scaffold(
        containerColor = ObsidianBase,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            if (!effectiveVaultFullscreen) {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = ObsidianSurface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                ),
                navigationIcon = {
                    IconButton(
                        onClick = {
                            when {
                                isSelecting -> selectedIds = emptySet()
                                currentSubpath.isNotBlank() -> {
                                    val parent = currentSubpath.substringBeforeLast('/', missingDelimiterValue = "")
                                    onNavigateToSubpath(parent)
                                }
                                else -> onClose()
                            }
                        },
                        modifier = Modifier.testTag("vault_back_button")
                    ) {
                        Icon(
                            imageVector = if (isSelecting) Icons.Rounded.Close else Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.action_back)
                        )
                    }
                },
                title = {
                    Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.EnhancedEncryption,
                                contentDescription = null,
                                tint = CinemaAmber,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = when {
                                    isSelecting -> stringResource(R.string.fm_selected_count, selectedIds.size)
                                    currentSubpath.isNotBlank() -> currentSubpath.substringAfterLast('/')
                                    else -> session.manifest.name
                                },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = "${session.location.storageLabel} • ${session.entries.size} dosya • ${FormatUtils.formatFileSize(session.totalOriginalBytes).ifEmpty { "0 B" }}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                actions = {
                    if (!isSelecting) {
                        IconButton(
                            onClick = { showCreateSubfolderDialog = true },
                            modifier = Modifier.testTag("vault_new_subfolder_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CreateNewFolder,
                                contentDescription = stringResource(R.string.vault_new_subfolder_action),
                                tint = CloudCyan
                            )
                        }
                    }
                    if (currentEntries.isNotEmpty() || currentFolders.isNotEmpty()) {
                        IconButton(
                            onClick = { onToggleGalleryView(!isGalleryView) },
                            modifier = Modifier.testTag("vault_view_mode_toggle")
                        ) {
                            Icon(
                                imageVector = if (isGalleryView) Icons.AutoMirrored.Rounded.ViewList else Icons.Rounded.GridView,
                                contentDescription = stringResource(
                                    if (isGalleryView) R.string.vault_switch_to_list else R.string.vault_switch_to_gallery
                                ),
                                tint = CinemaAmber
                            )
                        }
                    }
                    if (filteredEntries.isNotEmpty()) {
                        IconButton(
                            onClick = {
                                selectedIds = if (selectedIds.size == filteredEntries.size) {
                                    emptySet()
                                } else {
                                    filteredEntries.map { it.entryId }.toSet()
                                }
                            },
                            modifier = Modifier.testTag("vault_select_all_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SelectAll,
                                contentDescription = stringResource(R.string.fm_select_all),
                                tint = if (isSelecting) CinemaAmber else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                    if (!isSelecting) {
                        IconButton(
                            onClick = {
                                manuallyExitedVaultKey = null
                                isVaultFullscreen = true
                            },
                            modifier = Modifier.testTag("vault_enter_fullscreen_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Fullscreen,
                                contentDescription = appStrings.actionFullscreen,
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                    TextButton(
                        onClick = onLockAndClose,
                        modifier = Modifier.testTag("vault_lock_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = ReelCoral,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.vault_action_lock),
                            color = ReelCoral,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            )
            }
        },
        floatingActionButton = {
            if (!isSelecting && !session.isLoading && !effectiveVaultFullscreen) {
                ExtendedFloatingActionButton(
                    onClick = onAddFiles,
                    containerColor = CinemaAmber,
                    contentColor = ObsidianBase,
                    icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                    text = { Text(stringResource(R.string.vault_add_files_btn), fontWeight = FontWeight.Bold) },
                    modifier = Modifier.testTag("vault_add_files_fab")
                )
            }
        },
        bottomBar = {
            if (isSelecting) {
                Surface(
                    color = ObsidianSurfaceElevated,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("vault_selection_bottom_bar")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .windowInsetsPadding(WindowInsets.navigationBars)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = { pendingDecryptEntries = selectedEntries },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = CinemaAmber,
                                contentColor = ObsidianBase
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("vault_decrypt_selected_button")
                        ) {
                            Icon(Icons.Rounded.LockOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.vault_decrypt_action_short),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (session.folders.isNotEmpty()) {
                            OutlinedButton(
                                onClick = { pendingMoveEntryIds = selectedIds },
                                border = BorderStroke(1.dp, CloudCyan),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                modifier = Modifier.testTag("vault_move_selected_subfolder_button")
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Rounded.DriveFileMove,
                                    contentDescription = null,
                                    tint = CloudCyan,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = stringResource(R.string.vault_move_to_subfolder_action),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = CloudCyan,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1
                                )
                            }
                        }
                        IconButton(
                            onClick = { pendingDeleteEntries = selectedEntries },
                            modifier = Modifier.testTag("vault_delete_selected_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = stringResource(R.string.action_delete),
                                tint = ReelCoral
                            )
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (session.isLoading) {
                LinearProgressIndicator(
                    color = CinemaAmber,
                    trackColor = ObsidianSurfaceElevated,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // Subfolder breadcrumb strip (shown whenever navigated into a subfolder or when subfolders exist)
            if (!effectiveVaultFullscreen && (currentSubpath.isNotBlank() || session.folders.isNotEmpty())) {
                VaultSubpathBreadcrumbs(
                    vaultName = session.manifest.name,
                    currentSubpath = currentSubpath,
                    onNavigate = onNavigateToSubpath
                )
            }

            // Filter & Gallery column controls bar
            if (!effectiveVaultFullscreen && (currentEntries.isNotEmpty() || currentFolders.isNotEmpty())) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    VaultFilterChip(
                        label = "${stringResource(R.string.vault_filter_all)} (${currentFolders.size + currentEntries.size})",
                        selected = activeFilter == VaultMediaFilter.ALL,
                        onClick = { activeFilter = VaultMediaFilter.ALL },
                        testTag = "vault_filter_all"
                    )
                    if (imageCount > 0) {
                        VaultFilterChip(
                            label = "${stringResource(R.string.vault_filter_images)} ($imageCount)",
                            selected = activeFilter == VaultMediaFilter.IMAGES,
                            onClick = { activeFilter = VaultMediaFilter.IMAGES },
                            testTag = "vault_filter_images"
                        )
                    }
                    if (videoCount > 0) {
                        VaultFilterChip(
                            label = "${stringResource(R.string.vault_filter_videos)} ($videoCount)",
                            selected = activeFilter == VaultMediaFilter.VIDEOS,
                            onClick = { activeFilter = VaultMediaFilter.VIDEOS },
                            testTag = "vault_filter_videos"
                        )
                    }
                    if (otherCount > 0) {
                        VaultFilterChip(
                            label = "${stringResource(R.string.vault_filter_files)} ($otherCount)",
                            selected = activeFilter == VaultMediaFilter.FILES,
                            onClick = { activeFilter = VaultMediaFilter.FILES },
                            testTag = "vault_filter_files"
                        )
                    }
                    if (isGalleryView) {
                        Surface(
                            onClick = {
                                val nextCols = when (gridColumns) {
                                    2 -> 3
                                    3 -> 4
                                    else -> 2
                                }
                                onChangeGridColumns(nextCols)
                            },
                            shape = RoundedCornerShape(10.dp),
                            color = ObsidianSurfaceElevated,
                            border = BorderStroke(1.dp, CinemaAmber.copy(alpha = 0.55f)),
                            modifier = Modifier.testTag("vault_grid_columns_button")
                        ) {
                            Text(
                                text = "${gridColumns}x",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = CinemaAmber,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                            )
                        }
                    }
                }
            } else if (!effectiveVaultFullscreen && currentSubpath.isBlank()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = CinemaAmberContainer.copy(alpha = 0.25f),
                    border = BorderStroke(1.dp, CinemaAmber.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Shield,
                            contentDescription = null,
                            tint = CinemaAmber,
                            modifier = Modifier.size(22.dp)
                        )
                        Text(
                            text = stringResource(R.string.vault_security_banner_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            val visibleFolders = if (showFoldersInCurrentView) currentFolders else emptyList()

            if (visibleFolders.isEmpty() && filteredEntries.isEmpty() && !session.isLoading) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.LockOpen,
                            contentDescription = null,
                            tint = CinemaAmber.copy(alpha = 0.7f),
                            modifier = Modifier.size(56.dp)
                        )
                        Text(
                            text = stringResource(R.string.vault_empty_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.vault_empty_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(
                            onClick = { showCreateSubfolderDialog = true },
                            border = BorderStroke(1.dp, CloudCyan),
                            modifier = Modifier.testTag("vault_empty_new_folder_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CreateNewFolder,
                                contentDescription = null,
                                tint = CloudCyan,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.vault_new_subfolder_action),
                                color = CloudCyan,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            } else if (isGalleryView) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(gridColumns.coerceIn(2, 4)),
                    contentPadding = PaddingValues(
                        start = dimens.screenHorizontalPadding,
                        end = dimens.screenHorizontalPadding,
                        top = if (effectiveVaultFullscreen) 68.dp else 4.dp,
                        bottom = if (effectiveVaultFullscreen) 24.dp else 92.dp
                    ),
                    horizontalArrangement = Arrangement.spacedBy(if (dimens.isCompactPhone) 6.dp else 8.dp),
                    verticalArrangement = Arrangement.spacedBy(if (dimens.isCompactPhone) 6.dp else 8.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("vault_entries_gallery_grid")
                ) {
                    items(visibleFolders, key = { "vfolder_${it.folderId}" }) { folder ->
                        VaultSubfolderGridTile(
                            folder = folder,
                            itemCount = childItemCountUnderFolder(folder.fullPath),
                            onOpen = { onNavigateToSubpath(folder.fullPath) },
                            onRename = { renamingFolder = folder },
                            onDecryptFolder = {
                                val subEntries = entriesUnderFolder(folder.fullPath)
                                if (subEntries.isNotEmpty()) {
                                    pendingDecryptEntries = subEntries
                                }
                            },
                            hasDecryptableEntries = entriesUnderFolder(folder.fullPath).isNotEmpty(),
                            onDelete = { deletingFolder = folder }
                        )
                    }
                    items(filteredEntries, key = { it.entryId }) { entry ->
                        val isSelected = entry.entryId in selectedIds
                        val thumb = vaultThumbnails[entry.entryId]
                        LaunchedEffect(entry.entryId, thumb == null) {
                            if (thumb == null) {
                                onRequestEntryThumbnail(entry)
                            }
                        }
                        VaultGalleryGridTile(
                            entry = entry,
                            thumbInfo = thumb,
                            isSelected = isSelected,
                            isSelecting = isSelecting,
                            canMoveToSubfolder = session.folders.isNotEmpty(),
                            onClick = {
                                if (isSelecting) {
                                    selectedIds = if (isSelected) selectedIds - entry.entryId else selectedIds + entry.entryId
                                } else {
                                    onPreviewEntry(entry)
                                }
                            },
                            onLongClick = {
                                selectedIds = if (isSelected) selectedIds - entry.entryId else selectedIds + entry.entryId
                            },
                            onPreview = { onPreviewEntry(entry) },
                            onDecrypt = { pendingDecryptEntries = listOf(entry) },
                            onMoveToSubfolder = { pendingMoveEntryIds = setOf(entry.entryId) },
                            onDelete = { pendingDeleteEntries = listOf(entry) }
                        )
                    }
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(
                        start = dimens.screenHorizontalPadding,
                        end = dimens.screenHorizontalPadding,
                        top = if (effectiveVaultFullscreen) 68.dp else 4.dp,
                        bottom = if (effectiveVaultFullscreen) 24.dp else 92.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(if (dimens.isCompactPhone) 6.dp else 8.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("vault_entries_list")
                ) {
                    items(visibleFolders, key = { "vfolder_${it.folderId}" }) { folder ->
                        VaultSubfolderRowCard(
                            folder = folder,
                            itemCount = childItemCountUnderFolder(folder.fullPath),
                            onOpen = { onNavigateToSubpath(folder.fullPath) },
                            onRename = { renamingFolder = folder },
                            onDecryptFolder = {
                                val subEntries = entriesUnderFolder(folder.fullPath)
                                if (subEntries.isNotEmpty()) {
                                    pendingDecryptEntries = subEntries
                                }
                            },
                            hasDecryptableEntries = entriesUnderFolder(folder.fullPath).isNotEmpty(),
                            onDelete = { deletingFolder = folder }
                        )
                    }
                    items(filteredEntries, key = { it.entryId }) { entry ->
                        val isSelected = entry.entryId in selectedIds
                        val thumb = vaultThumbnails[entry.entryId]
                        LaunchedEffect(entry.entryId, thumb == null) {
                            if (thumb == null) {
                                onRequestEntryThumbnail(entry)
                            }
                        }
                        VaultEntryRowCard(
                            entry = entry,
                            thumbInfo = thumb,
                            isSelected = isSelected,
                            isSelecting = isSelecting,
                            canMoveToSubfolder = session.folders.isNotEmpty(),
                            onClick = {
                                if (isSelecting) {
                                    selectedIds = if (isSelected) selectedIds - entry.entryId else selectedIds + entry.entryId
                                } else {
                                    onPreviewEntry(entry)
                                }
                            },
                            onLongClick = {
                                selectedIds = if (isSelected) selectedIds - entry.entryId else selectedIds + entry.entryId
                            },
                            onPreview = { onPreviewEntry(entry) },
                            onDecrypt = { pendingDecryptEntries = listOf(entry) },
                            onMoveToSubfolder = { pendingMoveEntryIds = setOf(entry.entryId) },
                            onDelete = { pendingDeleteEntries = listOf(entry) }
                        )
                    }
                }
            }
        }
    }

    if (effectiveVaultFullscreen) {
        val vaultFsTitle = if (currentSubpath.isNotBlank()) {
            currentSubpath.substringAfterLast('/')
        } else {
            session.manifest.name
        }
        FloatingFullscreenTopBar(
            title = vaultFsTitle,
            showBackButton = true,
            onBack = {
                if (currentSubpath.isNotBlank()) {
                    val parent = currentSubpath.substringBeforeLast('/', missingDelimiterValue = "")
                    onNavigateToSubpath(parent)
                } else {
                    onClose()
                }
            },
            onExitFullscreen = {
                manuallyExitedVaultKey = vaultDirKey
                isVaultFullscreen = false
            },
            exitTestTag = "vault_exit_fullscreen_button",
            onLockVault = onLockAndClose,
            modifier = Modifier.align(Alignment.TopCenter)
        )
    }
    }

    // Decrypt destination chooser modal (Ana / Orijinal Alan vs İstenen Yol)
    pendingDecryptEntries?.let { targets ->
        DecryptVaultDestinationDialog(
            entries = targets,
            initialRemoveFromVault = true,
            onDecryptToOriginal = { removeAfter ->
                pendingDecryptEntries = null
                selectedIds = selectedIds - targets.map { it.entryId }.toSet()
                onDecryptToOriginal(targets, removeAfter)
            },
            onDecryptToChosenPath = { removeAfter ->
                pendingDecryptEntries = null
                selectedIds = selectedIds - targets.map { it.entryId }.toSet()
                onDecryptToChosenFolder(targets, removeAfter)
            },
            onDismiss = { pendingDecryptEntries = null }
        )
    }

    // Create subfolder inside vault dialog
    if (showCreateSubfolderDialog) {
        var newName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCreateSubfolderDialog = false },
            containerColor = ObsidianSurfaceElevated,
            icon = { Icon(Icons.Rounded.CreateNewFolder, contentDescription = null, tint = CloudCyan) },
            title = { Text(stringResource(R.string.vault_new_subfolder_title)) },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text(stringResource(R.string.vault_new_subfolder_label)) },
                    placeholder = { Text("Belgeler") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("vault_new_subfolder_input")
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val trimmed = newName.trim()
                        if (trimmed.isNotEmpty()) {
                            showCreateSubfolderDialog = false
                            onCreateSubfolder(trimmed)
                        }
                    },
                    enabled = newName.trim().isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(containerColor = CinemaAmber, contentColor = ObsidianBase),
                    modifier = Modifier.testTag("vault_new_subfolder_confirm")
                ) {
                    Text(stringResource(R.string.vault_create_confirm), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateSubfolderDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    // Rename subfolder dialog
    renamingFolder?.let { folder ->
        var editedName by remember(folder.folderId) { mutableStateOf(folder.name) }
        AlertDialog(
            onDismissRequest = { renamingFolder = null },
            containerColor = ObsidianSurfaceElevated,
            title = { Text(stringResource(R.string.vault_rename_subfolder_title)) },
            text = {
                OutlinedTextField(
                    value = editedName,
                    onValueChange = { editedName = it },
                    label = { Text(stringResource(R.string.vault_new_subfolder_label)) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val trimmed = editedName.trim()
                        if (trimmed.isNotEmpty()) {
                            val id = folder.folderId
                            renamingFolder = null
                            onRenameSubfolder(id, trimmed)
                        }
                    },
                    enabled = editedName.trim().isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(containerColor = CinemaAmber, contentColor = ObsidianBase)
                ) {
                    Text(stringResource(R.string.action_rename), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { renamingFolder = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    // Move entries between vault subfolders dialog
    pendingMoveEntryIds?.let { idsToMove ->
        val destinations = remember(session.folders) {
            listOf("" to "Kasa Kökü (${session.manifest.name})") +
                session.folders.sortedBy { it.fullPath.lowercase() }.map { it.fullPath to it.fullPath }
        }
        AlertDialog(
            onDismissRequest = { pendingMoveEntryIds = null },
            containerColor = ObsidianSurfaceElevated,
            title = { Text(stringResource(R.string.vault_move_to_subfolder_title)) },
            text = {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 280.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(destinations, key = { it.first }) { (path, label) ->
                        val isCurrent = path == currentSubpath
                        Surface(
                            onClick = {
                                pendingMoveEntryIds = null
                                selectedIds = selectedIds - idsToMove
                                onMoveEntriesToSubfolder(idsToMove, path)
                            },
                            enabled = !isCurrent,
                            shape = RoundedCornerShape(10.dp),
                            color = if (isCurrent) ObsidianSurfaceHighest else ObsidianSurface,
                            border = BorderStroke(
                                1.dp,
                                if (isCurrent) CinemaAmber.copy(alpha = 0.4f) else MaterialTheme.colorScheme.outlineVariant
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("vault_move_dest_${path.ifBlank { "root" }}")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = if (path.isBlank()) Icons.Rounded.Home else Icons.Rounded.Folder,
                                    contentDescription = null,
                                    tint = if (path.isBlank()) CinemaAmber else CloudCyan,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (isCurrent) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { pendingMoveEntryIds = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    // Delete subfolder confirmation dialog
    deletingFolder?.let { folder ->
        val innerCount = entriesUnderFolder(folder.fullPath).size
        AlertDialog(
            onDismissRequest = { deletingFolder = null },
            containerColor = ObsidianSurfaceElevated,
            title = { Text(stringResource(R.string.delete_confirm_title)) },
            text = {
                Text(
                    if (innerCount > 0) {
                        "\"${folder.name}\" klasörü ve içindeki $innerCount şifreli dosya kalıcı olarak silinecek."
                    } else {
                        "\"${folder.name}\" klasörü silinecek."
                    }
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val path = folder.fullPath
                        deletingFolder = null
                        onDeleteSubfolder(path)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ReelCoral, contentColor = ObsidianBase)
                ) {
                    Text(stringResource(R.string.action_delete), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingFolder = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    // Delete entries confirmation dialog
    pendingDeleteEntries?.let { targets ->
        AlertDialog(
            onDismissRequest = { pendingDeleteEntries = null },
            containerColor = ObsidianSurfaceElevated,
            title = { Text(stringResource(R.string.delete_confirm_title)) },
            text = {
                Text(
                    if (targets.size == 1) {
                        stringResource(R.string.delete_confirm_desc, targets.first().originalName)
                    } else {
                        stringResource(R.string.fm_delete_multi_confirm_desc, targets.size)
                    }
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDeleteEntries = null
                        selectedIds = selectedIds - targets.map { it.entryId }.toSet()
                        onDeleteEntries(targets)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ReelCoral,
                        contentColor = ObsidianBase
                    ),
                    modifier = Modifier.testTag("vault_confirm_delete_button")
                ) {
                    Text(stringResource(R.string.action_delete), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteEntries = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun VaultSubpathBreadcrumbs(
    vaultName: String,
    currentSubpath: String,
    onNavigate: (String) -> Unit
) {
    val segments = remember(currentSubpath) {
        if (currentSubpath.isBlank()) emptyList() else currentSubpath.split('/').filter { it.isNotBlank() }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(ObsidianSurface.copy(alpha = 0.7f))
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Surface(
            onClick = { onNavigate("") },
            shape = RoundedCornerShape(8.dp),
            color = if (segments.isEmpty()) CinemaAmberContainer else ObsidianSurfaceElevated,
            modifier = Modifier.testTag("vault_breadcrumb_root")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Home,
                    contentDescription = null,
                    tint = if (segments.isEmpty()) CinemaAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = vaultName,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (segments.isEmpty()) FontWeight.Bold else FontWeight.Medium,
                    color = if (segments.isEmpty()) CinemaAmber else MaterialTheme.colorScheme.onSurface
                )
            }
        }
        segments.forEachIndexed { idx, seg ->
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp)
            )
            val targetPath = segments.take(idx + 1).joinToString("/")
            val isLast = idx == segments.lastIndex
            Surface(
                onClick = { if (!isLast) onNavigate(targetPath) },
                shape = RoundedCornerShape(8.dp),
                color = if (isLast) CinemaAmberContainer else ObsidianSurfaceElevated,
                modifier = Modifier.testTag("vault_breadcrumb_$idx")
            ) {
                Text(
                    text = seg,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (isLast) FontWeight.Bold else FontWeight.Medium,
                    color = if (isLast) CinemaAmber else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }
    }
}

@Composable
private fun VaultSubfolderGridTile(
    folder: VaultFolderRecord,
    itemCount: Int,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDecryptFolder: () -> Unit,
    hasDecryptableEntries: Boolean,
    onDelete: () -> Unit
) {
    val dimens = LocalDriveCineDimens.current
    var showMenu by remember { mutableStateOf(false) }
    val tileCorner = if (dimens.isCompactPhone) 10.dp else 14.dp

    Surface(
        onClick = onOpen,
        shape = RoundedCornerShape(tileCorner),
        color = ObsidianSurface,
        border = BorderStroke(1.dp, CloudCyan.copy(alpha = 0.55f)),
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(0.92f)
            .testTag("vault_subfolder_tile_${folder.folderId}")
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(CloudCyan.copy(alpha = 0.08f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Folder,
                    contentDescription = folder.name,
                    tint = CloudCyan,
                    modifier = Modifier.size(if (dimens.isCompactPhone) 40.dp else 48.dp)
                )
            }

            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color(0xDD080B10))
                        )
                    )
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            ) {
                Column {
                    Text(
                        text = folder.name,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "$itemCount öğe",
                        style = MaterialTheme.typography.labelSmall,
                        color = CloudCyan,
                        maxLines = 1
                    )
                }
            }

            Box(modifier = Modifier.align(Alignment.TopEnd)) {
                IconButton(
                    onClick = { showMenu = true },
                    modifier = Modifier.testTag("vault_subfolder_menu_${folder.folderId}")
                ) {
                    Surface(shape = CircleShape, color = Color(0x990D1117)) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = "Klasör seçenekleri",
                            tint = Color.White,
                            modifier = Modifier.padding(4.dp).size(18.dp)
                        )
                    }
                }
                VaultSubfolderDropdownMenu(
                    expanded = showMenu,
                    onDismiss = { showMenu = false },
                    onOpen = onOpen,
                    onRename = onRename,
                    onDecryptFolder = if (hasDecryptableEntries) onDecryptFolder else null,
                    onDelete = onDelete
                )
            }
        }
    }
}

@Composable
private fun VaultSubfolderRowCard(
    folder: VaultFolderRecord,
    itemCount: Int,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDecryptFolder: () -> Unit,
    hasDecryptableEntries: Boolean,
    onDelete: () -> Unit
) {
    val dimens = LocalDriveCineDimens.current
    var showMenu by remember { mutableStateOf(false) }
    val rowCorner = if (dimens.isCompactPhone) 11.dp else 14.dp

    Surface(
        onClick = onOpen,
        shape = RoundedCornerShape(rowCorner),
        color = ObsidianSurface,
        border = BorderStroke(1.dp, CloudCyan.copy(alpha = 0.5f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("vault_subfolder_row_${folder.folderId}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = if (dimens.isCompactPhone) 9.dp else 12.dp,
                    top = if (dimens.isCompactPhone) 7.dp else 10.dp,
                    bottom = if (dimens.isCompactPhone) 7.dp else 10.dp,
                    end = 4.dp
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (dimens.isCompactPhone) 9.dp else 12.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(if (dimens.isCompactPhone) 8.dp else 10.dp),
                color = CloudCyan.copy(alpha = 0.14f),
                modifier = Modifier.size(if (dimens.isCompactPhone) 40.dp else 48.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Folder,
                        contentDescription = null,
                        tint = CloudCyan,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = folder.name,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "$itemCount öğe",
                    style = MaterialTheme.typography.labelSmall,
                    color = CloudCyan
                )
            }
            Box {
                IconButton(
                    onClick = { showMenu = true },
                    modifier = Modifier.testTag("vault_subfolder_row_menu_${folder.folderId}")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "Klasör seçenekleri",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                VaultSubfolderDropdownMenu(
                    expanded = showMenu,
                    onDismiss = { showMenu = false },
                    onOpen = onOpen,
                    onRename = onRename,
                    onDecryptFolder = if (hasDecryptableEntries) onDecryptFolder else null,
                    onDelete = onDelete
                )
            }
        }
    }
}

@Composable
private fun VaultSubfolderDropdownMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDecryptFolder: (() -> Unit)?,
    onDelete: () -> Unit
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = ObsidianSurfaceElevated
    ) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.action_open)) },
            leadingIcon = { Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = CloudCyan) },
            onClick = {
                onDismiss()
                onOpen()
            }
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.action_rename)) },
            leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) },
            onClick = {
                onDismiss()
                onRename()
            }
        )
        if (onDecryptFolder != null) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.vault_decrypt_subfolder_action)) },
                leadingIcon = { Icon(Icons.Rounded.LockOpen, contentDescription = null, tint = CinemaAmber) },
                onClick = {
                    onDismiss()
                    onDecryptFolder()
                }
            )
        }
        DropdownMenuItem(
            text = { Text(stringResource(R.string.action_delete), color = ReelCoral) },
            leadingIcon = { Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = ReelCoral) },
            onClick = {
                onDismiss()
                onDelete()
            }
        )
    }
}

@Composable
private fun VaultFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, style = MaterialTheme.typography.labelMedium) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = CinemaAmber.copy(alpha = 0.22f),
            selectedLabelColor = CinemaAmber,
            containerColor = ObsidianSurfaceElevated,
            labelColor = MaterialTheme.colorScheme.onSurfaceVariant
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            selectedBorderColor = CinemaAmber,
            borderColor = MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = Modifier.testTag(testTag)
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VaultGalleryGridTile(
    entry: VaultEntryRecord,
    thumbInfo: VaultThumbInfo?,
    isSelected: Boolean,
    isSelecting: Boolean,
    canMoveToSubfolder: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onPreview: () -> Unit,
    onDecrypt: () -> Unit,
    onMoveToSubfolder: () -> Unit,
    onDelete: () -> Unit
) {
    val dimens = LocalDriveCineDimens.current
    val context = LocalContext.current
    var showMenu by remember { mutableStateOf(false) }
    val isVideo = MediaFileClassifier.isVideo(entry.originalName, entry.mimeType)
    val isImage = MediaFileClassifier.isImage(entry.originalName, entry.mimeType)
    val ext = MediaFileClassifier.extensionOf(entry.originalName).uppercase()
    val isPdf = ext == "PDF" || entry.mimeType.equals("application/pdf", ignoreCase = true)
    val isArchive = ext in setOf("ZIP", "RAR", "TAR", "GZ", "TGZ")

    val (fallbackIcon, accent) = when {
        isVideo -> Icons.Rounded.Movie to CinemaAmber
        isImage -> Icons.Rounded.Image to ReelCoral
        isPdf -> Icons.Rounded.PictureAsPdf to ReelCoral
        isArchive -> Icons.Rounded.FolderZip to CinemaAmber
        else -> Icons.Rounded.Description to CloudCyan
    }

    val tileCorner = if (dimens.isCompactPhone) 10.dp else 14.dp
    Surface(
        shape = RoundedCornerShape(tileCorner),
        color = if (isSelected) ObsidianSurfaceHighest else ObsidianSurface,
        border = BorderStroke(
            width = if (isSelected) 2.dp else 1.dp,
            color = if (isSelected) CinemaAmber else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(0.92f)
            .clip(RoundedCornerShape(tileCorner))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .testTag("vault_gallery_tile_${entry.entryId}")
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            val thumbFile = thumbInfo?.localFilePath?.let { File(it) }?.takeIf { it.isFile }
            val textSnippet = thumbInfo?.textSnippet?.takeIf { it.isNotBlank() }

            if (thumbFile != null) {
                AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(thumbFile)
                        .crossfade(true)
                        .build(),
                    contentDescription = entry.originalName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else if (textSnippet != null) {
                // Live text preview card for encrypted TXT/MD/JSON/code files
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(ObsidianSurfaceElevated)
                        .padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 38.dp)
                ) {
                    Text(
                        text = textSnippet,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp,
                            lineHeight = 12.sp
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 7,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(accent.copy(alpha = 0.10f)),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = fallbackIcon,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(if (dimens.isCompactPhone) 26.dp else 34.dp)
                        )
                        if (ext.isNotBlank() && !isImage && !isVideo) {
                            Text(
                                text = ext.take(5),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = accent
                            )
                        }
                    }
                }
            }

            // PDF badge when showing rendered page preview
            if (isPdf && thumbFile != null) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Color(0xCC0D1117),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                ) {
                    Text(
                        text = "PDF",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReelCoral,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            // Video center play indicator + duration badge
            if (isVideo) {
                Surface(
                    shape = CircleShape,
                    color = Color(0xB30D1117),
                    border = BorderStroke(1.dp, CinemaAmber.copy(alpha = 0.8f)),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(if (dimens.isCompactPhone) 30.dp else 38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            tint = CinemaAmber,
                            modifier = Modifier.size(if (dimens.isCompactPhone) 18.dp else 24.dp)
                        )
                    }
                }
                thumbInfo?.durationMillis?.takeIf { it > 0L }?.let { dur ->
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = Color(0xCC0D1117),
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(6.dp)
                    ) {
                        Text(
                            text = FormatUtils.formatDuration(dur),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            // Bottom gradient scrim + filename
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color(0xDD080B10))
                        )
                    )
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            ) {
                Column {
                    Text(
                        text = entry.originalName,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = FormatUtils.formatFileSize(entry.originalSizeBytes).ifEmpty { "0 B" },
                        style = MaterialTheme.typography.labelSmall,
                        color = CinemaAmber,
                        maxLines = 1
                    )
                }
            }

            // Top-right selection badge or overflow menu
            if (isSelecting) {
                Surface(
                    shape = CircleShape,
                    color = Color(0xB30D1117),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                ) {
                    Icon(
                        imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                        contentDescription = null,
                        tint = if (isSelected) CinemaAmber else Color.White,
                        modifier = Modifier.padding(2.dp).size(22.dp)
                    )
                }
            } else {
                Box(modifier = Modifier.align(Alignment.TopEnd)) {
                    IconButton(
                        onClick = { showMenu = true },
                        modifier = Modifier.testTag("vault_tile_menu_${entry.entryId}")
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = Color(0x990D1117)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = "Kasa dosya seçenekleri",
                                tint = Color.White,
                                modifier = Modifier.padding(4.dp).size(18.dp)
                            )
                        }
                    }
                    VaultEntryDropdownMenu(
                        expanded = showMenu,
                        onDismiss = { showMenu = false },
                        onPreview = onPreview,
                        onDecrypt = onDecrypt,
                        onMoveToSubfolder = if (canMoveToSubfolder) onMoveToSubfolder else null,
                        onDelete = onDelete
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VaultEntryRowCard(
    entry: VaultEntryRecord,
    thumbInfo: VaultThumbInfo?,
    isSelected: Boolean,
    isSelecting: Boolean,
    canMoveToSubfolder: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onPreview: () -> Unit,
    onDecrypt: () -> Unit,
    onMoveToSubfolder: () -> Unit,
    onDelete: () -> Unit
) {
    val dimens = LocalDriveCineDimens.current
    val context = LocalContext.current
    var showMenu by remember { mutableStateOf(false) }
    val isVideo = MediaFileClassifier.isVideo(entry.originalName, entry.mimeType)
    val isImage = MediaFileClassifier.isImage(entry.originalName, entry.mimeType)
    val ext = MediaFileClassifier.extensionOf(entry.originalName).uppercase()
    val isPdf = ext == "PDF" || entry.mimeType.equals("application/pdf", ignoreCase = true)
    val (icon, accent) = when {
        isVideo -> Icons.Rounded.Movie to CinemaAmber
        isImage -> Icons.Rounded.Image to ReelCoral
        isPdf -> Icons.Rounded.PictureAsPdf to ReelCoral
        else -> Icons.Rounded.Description to CloudCyan
    }

    val rowCorner = if (dimens.isCompactPhone) 11.dp else 14.dp
    Surface(
        shape = RoundedCornerShape(rowCorner),
        color = if (isSelected) ObsidianSurfaceHighest else ObsidianSurface,
        border = BorderStroke(
            width = if (isSelected) 2.dp else 1.dp,
            color = if (isSelected) CinemaAmber else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(rowCorner))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .testTag("vault_entry_${entry.entryId}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = if (dimens.isCompactPhone) 9.dp else 12.dp,
                    top = if (dimens.isCompactPhone) 7.dp else 10.dp,
                    bottom = if (dimens.isCompactPhone) 7.dp else 10.dp,
                    end = 4.dp
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (dimens.isCompactPhone) 9.dp else 12.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(if (dimens.isCompactPhone) 8.dp else 10.dp),
                color = accent.copy(alpha = 0.14f),
                modifier = Modifier.size(if (dimens.isCompactPhone) 44.dp else 52.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    val thumbFile = thumbInfo?.localFilePath?.let { File(it) }?.takeIf { it.isFile }
                    if (thumbFile != null) {
                        AsyncImage(
                            model = ImageRequest.Builder(context)
                                .data(thumbFile)
                                .crossfade(true)
                                .build(),
                            contentDescription = entry.originalName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                        if (isVideo) {
                            Surface(
                                shape = CircleShape,
                                color = Color(0xAA0D1117),
                                modifier = Modifier.size(22.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Rounded.PlayArrow,
                                        contentDescription = null,
                                        tint = CinemaAmber,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        }
                    } else {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = entry.originalName,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val durSuffix = thumbInfo?.durationMillis?.takeIf { it > 0L }?.let {
                    " • ${FormatUtils.formatDuration(it)}"
                }.orEmpty()
                Text(
                    text = "${FormatUtils.formatFileSize(entry.originalSizeBytes).ifEmpty { "0 B" }}$durSuffix",
                    style = MaterialTheme.typography.labelSmall,
                    color = CinemaAmber
                )
                if (entry.originalParentPath.isNotBlank()) {
                    Text(
                        text = "Orijinal: ${entry.originalParentPath}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (isSelecting) {
                Icon(
                    imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                    contentDescription = null,
                    tint = if (isSelected) CinemaAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 10.dp)
                )
            } else {
                Box {
                    IconButton(
                        onClick = { showMenu = true },
                        modifier = Modifier.testTag("vault_entry_menu_${entry.entryId}")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = "Kasa dosya seçenekleri",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    VaultEntryDropdownMenu(
                        expanded = showMenu,
                        onDismiss = { showMenu = false },
                        onPreview = onPreview,
                        onDecrypt = onDecrypt,
                        onMoveToSubfolder = if (canMoveToSubfolder) onMoveToSubfolder else null,
                        onDelete = onDelete
                    )
                }
            }
        }
    }
}

@Composable
private fun VaultEntryDropdownMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onPreview: () -> Unit,
    onDecrypt: () -> Unit,
    onMoveToSubfolder: (() -> Unit)?,
    onDelete: () -> Unit
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = ObsidianSurfaceElevated
    ) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.vault_action_preview)) },
            leadingIcon = { Icon(Icons.Rounded.Visibility, contentDescription = null) },
            onClick = {
                onDismiss()
                onPreview()
            }
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.vault_decrypt_action_short)) },
            leadingIcon = { Icon(Icons.Rounded.LockOpen, contentDescription = null, tint = CinemaAmber) },
            onClick = {
                onDismiss()
                onDecrypt()
            }
        )
        if (onMoveToSubfolder != null) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.vault_move_to_subfolder_action)) },
                leadingIcon = { Icon(Icons.AutoMirrored.Rounded.DriveFileMove, contentDescription = null, tint = CloudCyan) },
                onClick = {
                    onDismiss()
                    onMoveToSubfolder()
                }
            )
        }
        DropdownMenuItem(
            text = { Text(stringResource(R.string.action_delete), color = ReelCoral) },
            leadingIcon = { Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = ReelCoral) },
            onClick = {
                onDismiss()
                onDelete()
            }
        )
    }
}
