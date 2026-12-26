package com.example

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.fragment.app.FragmentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.sources.LocalDeviceStorageClient
import com.example.data.sources.UsbStorageClient
import com.example.data.model.BrowserTab
import com.example.data.model.DriveDocument
import com.example.data.model.DriveUser
import com.example.data.model.DriveVideo
import com.example.data.model.MediaFileClassifier
import com.example.ui.screens.ArchiveViewerScreen
import com.example.ui.screens.BrowserScreen
import com.example.ui.screens.DocumentViewerEditorScreen
import com.example.ui.screens.EncryptOriginalsChoiceDialog
import com.example.ui.screens.EncryptedVaultScreen
import com.example.ui.screens.ImageViewerScreen
import com.example.ui.screens.InAppFolderPickerDialog
import com.example.ui.screens.MoveToVaultPickerDialog
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.UnlockVaultPasswordDialog
import com.example.ui.screens.VideoPlayerScreen
import com.example.ui.theme.DriveCineTheme
import com.example.ui.viewmodel.AuthUiState
import com.example.ui.viewmodel.DriveCineViewModel
import kotlinx.coroutines.launch

class MainActivity : FragmentActivity() {
    private val driveViewModel: DriveCineViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            val appSettings by driveViewModel.appSettings.collectAsStateWithLifecycle()

            LaunchedEffect(appSettings.theme.isLight) {
                val barStyle = if (appSettings.theme.isLight) {
                    SystemBarStyle.light(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT
                    )
                } else {
                    SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle
                )
            }

            DisposableEffect(appSettings.keepScreenOn) {
                if (appSettings.keepScreenOn) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                onDispose {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }

            DriveCineTheme(
                themePreset = appSettings.theme,
                fontScale = appSettings.clampedFontScale,
                compactMode = appSettings.compactMode,
                language = appSettings.language
            ) {
                DriveCineApp(viewModel = driveViewModel)
            }
        }
    }
}

@Composable
private fun DriveCineApp(
    viewModel: DriveCineViewModel
) {
    val context = LocalContext.current
    val activity = context.findActivity()
    val scope = rememberCoroutineScope()

    val authState by viewModel.authState.collectAsStateWithLifecycle()
    val browserState by viewModel.browserState.collectAsStateWithLifecycle()
    val thumbnailStates by viewModel.thumbnailStates.collectAsStateWithLifecycle()
    val folderCoverStates by viewModel.folderCoverStates.collectAsStateWithLifecycle()
    val batchThumbProgress by viewModel.batchThumbProgress.collectAsStateWithLifecycle()
    val playerSession by viewModel.playerSession.collectAsStateWithLifecycle()
    val imageSession by viewModel.imageSession.collectAsStateWithLifecycle()
    val documentSession by viewModel.documentSession.collectAsStateWithLifecycle()
    val isGridView by viewModel.isGridView.collectAsStateWithLifecycle()
    val gridColumns by viewModel.gridColumns.collectAsStateWithLifecycle()
    val useExternalPlayer by viewModel.useExternalPlayer.collectAsStateWithLifecycle()
    val playerVolume by viewModel.playerVolume.collectAsStateWithLifecycle()
    val videoThumbnailSeconds by viewModel.videoThumbnailSeconds.collectAsStateWithLifecycle()
    val slideshowPlan by viewModel.slideshowPlan.collectAsStateWithLifecycle()
    val sortOrder by viewModel.sortOrder.collectAsStateWithLifecycle()
    val savedPositions by viewModel.savedPositions.collectAsStateWithLifecycle()
    val savedSources by viewModel.savedSources.collectAsStateWithLifecycle()
    val directUsbDevices by viewModel.directUsbDevices.collectAsStateWithLifecycle()
    val mountedDirectUsbSources by viewModel.mountedDirectUsbSources.collectAsStateWithLifecycle()
    val savedUsbPasswordKeys by viewModel.savedUsbPasswordKeys.collectAsStateWithLifecycle()
    val tabs by viewModel.tabs.collectAsStateWithLifecycle()
    val activeTabId by viewModel.activeTabId.collectAsStateWithLifecycle()
    val selectedItemKeys by viewModel.selectedItemKeys.collectAsStateWithLifecycle()
    val isSelectionMode by viewModel.isSelectionMode.collectAsStateWithLifecycle()
    val clipboard by viewModel.clipboard.collectAsStateWithLifecycle()
    val transferProgress by viewModel.transferProgress.collectAsStateWithLifecycle()
    val localStorageStats by viewModel.localStorageStats.collectAsStateWithLifecycle()
    val itemProperties by viewModel.itemProperties.collectAsStateWithLifecycle()
    val showHiddenFiles by viewModel.showHiddenFiles.collectAsStateWithLifecycle()
    val mountedRemovableVolumes by viewModel.mountedRemovableVolumes.collectAsStateWithLifecycle()
    val favoriteBookmarks by viewModel.favoriteBookmarks.collectAsStateWithLifecycle()
    val vaultSession by viewModel.vaultSession.collectAsStateWithLifecycle()
    val vaultThumbnails by viewModel.vaultThumbnails.collectAsStateWithLifecycle()
    val vaultGalleryView by viewModel.vaultGalleryView.collectAsStateWithLifecycle()
    val vaultGridColumns by viewModel.vaultGridColumns.collectAsStateWithLifecycle()
    val vaultUnlockPrompt by viewModel.vaultUnlockPrompt.collectAsStateWithLifecycle()
    val moveToVaultPicker by viewModel.moveToVaultPicker.collectAsStateWithLifecycle()
    val pendingVaultEncryptConfirm by viewModel.pendingVaultEncryptConfirm.collectAsStateWithLifecycle()
    val discoveredVaults by viewModel.discoveredVaults.collectAsStateWithLifecycle()
    val archiveSession by viewModel.archiveSession.collectAsStateWithLifecycle()
    val inAppPickerState by viewModel.inAppPickerState.collectAsStateWithLifecycle()
    val appSettings by viewModel.appSettings.collectAsStateWithLifecycle()
    val isSettingsOpen by viewModel.isSettingsOpen.collectAsStateWithLifecycle()
    val selectedItems = remember(browserState, selectedItemKeys) {
        viewModel.getSelectedManagedItems()
    }
    val isCurrentFolderBookmarked = remember(browserState, favoriteBookmarks) {
        viewModel.isCurrentFolderBookmarked()
    }
    val vaultStorageTargets = remember(browserState, mountedRemovableVolumes, savedSources) {
        viewModel.getVaultStorageTargets()
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.onStoragePermissionStateResumed()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun launchAllFilesAccessSettings() {
        val host = activity ?: context
        val intent = LocalDeviceStorageClient.buildAllFilesAccessSettingsIntent(context).apply {
            if (activity == null) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val opened = runCatching {
            host.startActivity(intent)
            true
        }.getOrDefault(false)
        if (!opened) {
            runCatching {
                host.startActivity(
                    Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).apply {
                        if (activity == null) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                )
            }
        }
    }

    fun openDocumentExternally(doc: DriveDocument, editedText: String?) {
        scope.launch {
            viewModel.prepareDocumentContentUri(doc, editedText).onSuccess { contentUri ->
                val resolvedMime = MediaFileClassifier.guessMimeType(doc.name, doc.mimeType).let {
                    if (it.startsWith("application/vnd.google-apps.") || it == "application/octet-stream") "*/*" else it
                }
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(contentUri, resolvedMime)
                    clipData = ClipData.newRawUri(doc.name, contentUri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val opened = runCatching {
                    val chooser = Intent.createChooser(
                        intent,
                        context.getString(R.string.action_open_external)
                    ).apply {
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        if (activity == null) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    (activity ?: context).startActivity(chooser)
                    true
                }.getOrDefault(false)
                if (!opened) {
                    viewModel.showMessage("Bu dökümanı açabilecek harici uygulama bulunamadı.")
                }
            }.onFailure { err ->
                viewModel.showMessage(err.localizedMessage ?: "Döküman dış uygulamada açılamadı.")
            }
        }
    }

    fun shareDocumentFile(doc: DriveDocument, editedText: String?) {
        scope.launch {
            viewModel.prepareDocumentContentUri(doc, editedText).onSuccess { contentUri ->
                val resolvedMime = MediaFileClassifier.guessMimeType(doc.name, doc.mimeType).let {
                    if (it.startsWith("application/vnd.google-apps.") || it == "application/octet-stream") "*/*" else it
                }
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = resolvedMime
                    putExtra(Intent.EXTRA_STREAM, contentUri)
                    putExtra(Intent.EXTRA_SUBJECT, doc.name)
                    putExtra(Intent.EXTRA_TEXT, doc.name)
                    clipData = ClipData.newRawUri(doc.name, contentUri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                runCatching {
                    val chooser = Intent.createChooser(
                        shareIntent,
                        context.getString(R.string.action_share)
                    ).apply {
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        if (activity == null) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    (activity ?: context).startActivity(chooser)
                }
            }.onFailure { err ->
                viewModel.showMessage(err.localizedMessage ?: "Döküman paylaşılamadı.")
            }
        }
    }

    fun launchExternalVideoPlayer(video: DriveVideo): Boolean {
        val streamUri = viewModel.createExternalPlayerUri(video) ?: return false
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(streamUri, video.effectiveMimeType)
            putExtra(Intent.EXTRA_TITLE, video.name)
            putExtra("title", video.name)
            clipData = ClipData.newRawUri(video.name, streamUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return try {
            val chooser = Intent.createChooser(
                intent,
                context.getString(R.string.player_external_chooser_title)
            ).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (activity == null) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            (activity ?: context).startActivity(chooser)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun shareVideoStream(video: DriveVideo) {
        val streamUri = viewModel.createExternalPlayerUri(video) ?: return
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = video.effectiveMimeType
            putExtra(Intent.EXTRA_STREAM, streamUri)
            putExtra(Intent.EXTRA_SUBJECT, video.name)
            putExtra(Intent.EXTRA_TEXT, video.name)
            clipData = ClipData.newRawUri(video.name, streamUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            val chooser = Intent.createChooser(
                shareIntent,
                context.getString(R.string.player_share_action)
            ).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (activity == null) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            (activity ?: context).startActivity(chooser)
        }
    }

    fun openDeviceCastSettings() {
        val host = activity ?: context
        val castIntent = Intent(Settings.ACTION_CAST_SETTINGS).apply {
            if (activity == null) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val opened = runCatching {
            host.startActivity(castIntent)
            true
        }.getOrDefault(false)
        if (!opened) {
            runCatching {
                host.startActivity(
                    Intent(Settings.ACTION_DISPLAY_SETTINGS).apply {
                        if (activity == null) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                )
            }
        }
    }

    val importFilesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            viewModel.importFilesToCurrentFolder(uris)
        }
    }

    val safFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        val uri = data?.data
        if (uri != null) {
            viewModel.addInternalStorageTreeUri(uri, data.flags)
        }
    }

    fun shareSelectedFiles() {
        scope.launch {
            viewModel.prepareShareUrisForSelected().onSuccess { uris ->
                if (uris.isEmpty()) return@onSuccess
                val intent = if (uris.size == 1) {
                    Intent(Intent.ACTION_SEND).apply {
                        type = "*/*"
                        putExtra(Intent.EXTRA_STREAM, uris.first())
                        clipData = ClipData.newRawUri("file", uris.first())
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                } else {
                    val clip = ClipData.newRawUri("files", uris.first()).apply {
                        for (i in 1 until uris.size) {
                            addItem(ClipData.Item(uris[i]))
                        }
                    }
                    Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                        type = "*/*"
                        putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                        clipData = clip
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                }
                runCatching {
                    val chooser = Intent.createChooser(
                        intent,
                        context.getString(R.string.action_share)
                    ).apply {
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        if (activity == null) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    (activity ?: context).startActivity(chooser)
                }
            }.onFailure { err ->
                viewModel.showMessage(err.localizedMessage ?: "Dosyalar paylaşılamadı.")
            }
        }
    }

    val currentUser = (authState as? AuthUiState.SignedIn)?.user ?: DriveUser(
        displayName = "Dahili Depolama",
        emailAddress = "",
        photoLink = null
    )
    val activeVideoSession = playerSession
    val activePhotoSession = imageSession
    val activeDocSession = documentSession
    val activeVault = vaultSession
    val activeArchive = archiveSession
    when {
                isSettingsOpen -> {
                    SettingsScreen(
                        settings = appSettings,
                        isGridView = isGridView,
                        gridColumns = gridColumns,
                        showHiddenFiles = showHiddenFiles,
                        useExternalPlayer = useExternalPlayer,
                        videoThumbnailSeconds = videoThumbnailSeconds,
                        cacheSizeBytes = browserState.thumbCacheSizeBytes,
                        onSelectTheme = { preset -> viewModel.setAppTheme(preset) },
                        onSelectLanguage = { lang -> viewModel.setAppLanguage(lang) },
                        onSetFontScale = { scale -> viewModel.setFontScale(scale) },
                        onSetGridView = { grid -> viewModel.setGridView(grid) },
                        onSetGridColumns = { cols -> viewModel.setGridColumns(cols) },
                        onSetCompactMode = { enabled -> viewModel.setCompactMode(enabled) },
                        onSetShowHiddenFiles = { enabled -> viewModel.setShowHiddenFiles(enabled) },
                        onSetShowFileDetails = { enabled -> viewModel.setShowFileDetails(enabled) },
                        onSetConfirmBeforeDelete = { enabled -> viewModel.setConfirmBeforeDelete(enabled) },
                        onSetUseExternalPlayer = { enabled -> viewModel.setUseExternalPlayer(enabled) },
                        onSetAutoResumePlayback = { enabled -> viewModel.setAutoResumePlayback(enabled) },
                        onSetKeepScreenOn = { enabled -> viewModel.setKeepScreenOn(enabled) },
                        onSetAutoFullscreenFolders = { enabled -> viewModel.setAutoFullscreenFolders(enabled) },
                        onSetVideoThumbnailSeconds = { sec -> viewModel.setVideoThumbnailSeconds(sec) },
                        onClearCache = { viewModel.clearThumbnailCache() },
                        onResetAllSettings = { viewModel.resetAppSettings() },
                        onClose = { viewModel.closeSettings() }
                    )
                }

                activeDocSession != null -> {
                    DocumentViewerEditorScreen(
                        session = activeDocSession,
                        onSaveText = { edited -> viewModel.saveActiveDocumentText(edited) },
                        onExportToUri = { uri, edited -> viewModel.exportActiveDocumentToUri(uri, edited) },
                        onOpenExternally = { doc, edited -> openDocumentExternally(doc, edited) },
                        onShareDocument = { doc, edited -> shareDocumentFile(doc, edited) },
                        onRetryLoad = { viewModel.retryLoadDocument() },
                        onConsumeStatus = { viewModel.consumeDocumentStatus() },
                        onClose = { viewModel.closeDocumentViewer() }
                    )
                }

                activeVideoSession != null -> {
                    VideoPlayerScreen(
                        session = activeVideoSession,
                        okHttpClient = viewModel.okHttpClient,
                        thumbnailStates = thumbnailStates,
                        savedPositions = if (appSettings.autoResumePlayback) savedPositions else emptyMap(),
                        onCreateScrubSession = { video -> viewModel.createScrubPreviewSession(video) },
                        onLoadDriveSubtitles = { video -> viewModel.loadSubtitlesForVideo(video) },
                        onOpenInExternalPlayer = { video ->
                            val opened = launchExternalVideoPlayer(video)
                            if (!opened) {
                                viewModel.showMessage(
                                    context.getString(R.string.player_external_not_found)
                                )
                            }
                        },
                        onShareVideoStream = { video -> shareVideoStream(video) },
                        onOpenCastSettings = { openDeviceCastSettings() },
                        onRequestThumbnail = { video -> viewModel.ensureThumbnail(video) },
                        onSelectQueueIndex = { idx -> viewModel.selectQueueIndex(idx) },
                        onNext = { viewModel.playNextInQueue() },
                        onPrevious = { viewModel.playPreviousInQueue() },
                        onSaveProgress = { id, pos, dur -> viewModel.savePlaybackProgress(id, pos, dur) },
                        onClose = { viewModel.closeVideoPlayer() },
                        initialPlayerVolume = playerVolume,
                        onPlayerVolumeChange = { vol -> viewModel.setPlayerVolume(vol) }
                    )
                }

                activePhotoSession != null -> {
                    ImageViewerScreen(
                        session = activePhotoSession,
                        okHttpClient = viewModel.okHttpClient,
                        thumbnailStates = thumbnailStates,
                        slideshowPlan = slideshowPlan,
                        onUpdateSlideshowPlan = { plan -> viewModel.updateSlideshowPlan(plan) },
                        onSelectIndex = { idx -> viewModel.selectImageIndex(idx) },
                        onClose = { viewModel.closeImageViewer() }
                    )
                }

                activeArchive != null -> {
                    ArchiveViewerScreen(
                        session = activeArchive,
                        onNavigateSubpath = { sub -> viewModel.navigateArchiveSubpath(sub) },
                        onToggleSelectEntry = { path -> viewModel.toggleArchiveEntrySelection(path) },
                        onClearSelection = { viewModel.clearArchiveEntrySelection() },
                        onSubmitPassword = { pw -> viewModel.setArchivePassword(pw) },
                        onExtractToDefault = { selectedOnly ->
                            viewModel.extractActiveArchiveToDefaultFolder(
                                selectedPaths = if (selectedOnly) activeArchive.selectedEntryPaths else null,
                                createSubfolder = !selectedOnly
                            )
                        },
                        onExtractToChosenFolder = { selectedOnly ->
                            viewModel.openPickerToExtractActiveArchive(
                                selectedPaths = if (selectedOnly) activeArchive.selectedEntryPaths else null,
                                createSubfolder = !selectedOnly
                            )
                        },
                        onPreviewEntry = { entry -> viewModel.previewArchiveEntry(entry.fullPath) },
                        onAddFiles = { viewModel.openPickerToAddFilesToActiveArchive() },
                        onRemoveSelected = { viewModel.removeSelectedEntriesFromActiveArchive() },
                        onRepackArchive = { newName, pw, level ->
                            viewModel.repackActiveArchive(newName, pw, level)
                        },
                        onClose = { viewModel.closeArchiveViewer() },
                        onConsumeStatus = { viewModel.consumeArchiveStatusMessage() }
                    )
                }

                activeVault != null -> {
                    EncryptedVaultScreen(
                        session = activeVault,
                        vaultThumbnails = vaultThumbnails,
                        isGalleryView = vaultGalleryView,
                        gridColumns = vaultGridColumns,
                        onToggleGalleryView = { gallery -> viewModel.setVaultGalleryView(gallery) },
                        onChangeGridColumns = { cols -> viewModel.setVaultGridColumns(cols) },
                        onRequestEntryThumbnail = { entry -> viewModel.ensureVaultEntryThumbnail(entry) },
                        onNavigateToSubpath = { subpath -> viewModel.navigateVaultSubpath(subpath) },
                        onCreateSubfolder = { name -> viewModel.createVaultSubfolder(name) },
                        onRenameSubfolder = { folderId, newName -> viewModel.renameVaultSubfolder(folderId, newName) },
                        onDeleteSubfolder = { folderPath -> viewModel.deleteVaultSubfolder(folderPath) },
                        onMoveEntriesToSubfolder = { ids, targetSub -> viewModel.moveVaultEntriesToSubfolder(ids, targetSub) },
                        onAddFiles = { viewModel.openPickerToAddFilesToVault() },
                        onDecryptToOriginal = { entries, removeAfter ->
                            viewModel.decryptVaultEntriesToOriginal(entries, removeAfter)
                        },
                        onDecryptToChosenFolder = { entries, removeAfter ->
                            viewModel.openPickerToDecryptVaultEntries(entries, removeAfter)
                        },
                        onPreviewEntry = { entry -> viewModel.previewVaultEntry(entry) },
                        onDeleteEntries = { entries -> viewModel.deleteVaultEntries(entries) },
                        onLockAndClose = { viewModel.lockAndCloseVault() },
                        onClose = { viewModel.closeVaultSession() },
                        onConsumeStatus = { viewModel.consumeVaultStatusMessage() },
                        autoFullscreenFolders = appSettings.autoFullscreenFolders
                    )
                }

                else -> {
                    val canReturnToFolders = browserState.activeTab != BrowserTab.FOLDERS
                    BackHandler(
                        enabled = isSelectionMode ||
                            browserState.isSearchActive ||
                            browserState.breadcrumbs.size > 1 ||
                            canReturnToFolders
                    ) {
                        when {
                            isSelectionMode -> viewModel.clearSelection()
                            browserState.isSearchActive -> viewModel.toggleSearch(false)
                            browserState.activeTab != BrowserTab.FOLDERS -> viewModel.selectTab(BrowserTab.FOLDERS)
                            else -> viewModel.navigateUpFolder()
                        }
                    }

                    BrowserScreen(
                        user = currentUser,
                        isGoogleDriveConnected = false,
                        browserState = browserState,
                        thumbnailStates = thumbnailStates,
                        folderCoverStates = folderCoverStates,
                        batchThumbProgress = batchThumbProgress,
                        savedPositions = savedPositions,
                        savedSources = savedSources,
                        directUsbDevices = directUsbDevices,
                        mountedDirectUsbSources = mountedDirectUsbSources,
                        savedUsbPasswordKeys = savedUsbPasswordKeys,
                        hasUsbTreePermission = { uriStr -> viewModel.hasUsbTreePermission(uriStr) },
                        isGridView = isGridView,
                        gridColumns = gridColumns,
                        useExternalPlayer = useExternalPlayer,
                        videoThumbnailSeconds = videoThumbnailSeconds,
                        sortOrder = sortOrder,
                        onSelectTab = { tab -> viewModel.selectTab(tab) },
                        onOpenFolder = { folder -> viewModel.openFolder(folder) },
                        onRequestFolderCover = { folder -> viewModel.ensureFolderCover(folder) },
                        onNavigateBreadcrumb = { idx -> viewModel.navigateToBreadcrumb(idx) },
                        onNavigateUp = { viewModel.navigateUpFolder() },
                        onOpenVideo = { video ->
                            if (useExternalPlayer) {
                                val launched = launchExternalVideoPlayer(video)
                                if (!launched) {
                                    viewModel.showMessage(
                                        context.getString(R.string.player_external_not_found)
                                    )
                                    viewModel.openVideoPlayer(video)
                                }
                            } else {
                                viewModel.openVideoPlayer(video)
                            }
                        },
                        onOpenImage = { image -> viewModel.openImageViewer(image) },
                        onOpenDocument = { doc -> viewModel.openDocument(doc) },
                        onShareDocument = { doc -> shareDocumentFile(doc, null) },
                        onSelectFileFilter = { mode -> viewModel.setFileFilterMode(mode) },
                        onCreateNewDocument = { fileName, ext -> viewModel.createNewDocument(fileName, ext) },
                        onCreateNewFolder = { folderName -> viewModel.createNewFolder(folderName) },
                        onRenameDocument = { doc, newName -> viewModel.renameDocument(doc, newName) },
                        onDeleteDocument = { doc -> viewModel.deleteDocument(doc) },
                        onRequestThumbnail = { video -> viewModel.ensureThumbnail(video) },
                        onRequestImageThumbnail = { image -> viewModel.ensureImageThumbnail(image) },
                        onStartGenerateAllThumbnails = { viewModel.startGenerateAllThumbnails() },
                        onStopGenerateAllThumbnails = { viewModel.stopGenerateAllThumbnails() },
                        onToggleSearch = { active -> viewModel.toggleSearch(active) },
                        onSearchQueryChange = { q -> viewModel.updateSearchQuery(q) },
                        onSelectSortOrder = { order -> viewModel.setSortOrder(order) },
                        onSetGridView = { grid -> viewModel.setGridView(grid) },
                        onSetGridColumns = { cols -> viewModel.setGridColumns(cols) },
                        onSetUseExternalPlayer = { enabled -> viewModel.setUseExternalPlayer(enabled) },
                        onSetVideoThumbnailSeconds = { sec -> viewModel.setVideoThumbnailSeconds(sec) },
                        getSavedScrollPosition = { key -> viewModel.getSavedScrollPosition(key) },
                        onSaveScrollPosition = { key, idx, off -> viewModel.saveScrollPosition(key, idx, off) },
                        isAuthorizingDrive = false,
                        driveAuthError = null,
                        onConnectGoogleDrive = {},
                        onDismissDriveAuthError = {},
                        onManualDriveTokenSubmit = {},
                        onSelectSource = { sourceId -> viewModel.selectSource(sourceId) },
                        onSaveSource = { cfg -> viewModel.saveExternalSource(cfg) },
                        onDeleteSource = { sourceId -> viewModel.deleteExternalSource(sourceId) },
                        onTestSource = { cfg -> viewModel.testSourceConnection(cfg) },
                        onAddInternalStorageTreeUri = { uri, flags -> viewModel.addInternalStorageTreeUri(uri, flags) },
                        onOpenPickedInternalMedia = { uris -> viewModel.openPickedNativeMedia(uris) },
                        onRefreshDirectUsbDevices = { viewModel.refreshDirectUsbDevices() },
                        onScanDirectUsbDevice = { devName -> viewModel.scanDirectUsbDevice(devName) },
                        onGetSavedUsbPassword = { vid, pid, part -> viewModel.getSavedUsbPassword(vid, pid, part) },
                        onForgetSavedUsbPassword = { vid, pid, part -> viewModel.forgetSavedUsbPassword(vid, pid, part) },
                        onUnlockAndMountDirectUsb = { devName, part, pass, rememberPw ->
                            viewModel.unlockAndMountDirectUsbPartition(devName, part, pass, rememberPw)
                        },
                        onUnmountDirectUsbSource = { sourceId -> viewModel.unmountDirectUsbSource(sourceId) },
                        onRefresh = { viewModel.refresh() },
                        onLoadMore = { viewModel.loadNextPage() },
                        onClearThumbnailCache = { viewModel.clearThumbnailCache() },
                        onSignOut = { viewModel.signOut() },
                        onConsumeSnackbar = { viewModel.consumeSnackbar() },
                        tabs = tabs,
                        activeTabId = activeTabId,
                        selectedItemKeys = selectedItemKeys,
                        selectedItems = selectedItems,
                        isSelectionMode = isSelectionMode,
                        clipboard = clipboard,
                        transferProgress = transferProgress,
                        localStorageStats = localStorageStats,
                        itemProperties = itemProperties,
                        showHiddenFiles = showHiddenFiles,
                        onSwitchFileTab = { tabId -> viewModel.switchTab(tabId) },
                        onOpenNewFileTab = { srcId -> viewModel.openNewTab(srcId) },
                        onDuplicateCurrentTab = { viewModel.duplicateCurrentTab() },
                        onOpenFolderInNewTab = { folder -> viewModel.openFolderInNewTab(folder) },
                        onCloseFileTab = { tabId -> viewModel.closeTab(tabId) },
                        onToggleSelectionMode = { viewModel.toggleSelectionMode() },
                        onToggleItemSelection = { key -> viewModel.toggleItemSelection(key) },
                        onClearSelection = { viewModel.clearSelection() },
                        onSelectAllVisible = { viewModel.selectAllVisible() },
                        onInvertSelection = { viewModel.invertSelection() },
                        onBuildFolderItem = { folder -> viewModel.buildManagedItemFromFolder(folder) },
                        onBuildVideoItem = { video -> viewModel.buildManagedItemFromVideo(video) },
                        onBuildImageItem = { image -> viewModel.buildManagedItemFromImage(image) },
                        onBuildDocumentItem = { doc -> viewModel.buildManagedItemFromDocument(doc) },
                        onCopySelected = { viewModel.copySelectedItems() },
                        onCutSelected = { viewModel.cutSelectedItems() },
                        onCopySingleItem = { item -> viewModel.copySingleItem(item) },
                        onCutSingleItem = { item -> viewModel.cutSingleItem(item) },
                        onClearClipboard = { viewModel.clearClipboard() },
                        onCancelTransfer = { viewModel.cancelTransfer() },
                        onPasteClipboardHere = { viewModel.pasteClipboardHere() },
                        onRenameManagedItem = { item, newName -> viewModel.renameManagedItem(item, newName) },
                        onDeleteSelectedItems = { viewModel.deleteSelectedItems() },
                        onDeleteSingleItem = { item -> viewModel.deleteSingleItem(item) },
                        onDuplicateManagedItem = { item -> viewModel.duplicateManagedItem(item) },
                        onCompressSelectedToZip = { zipName -> viewModel.compressSelectedToZip(zipName) },
                        onExtractZipItem = { item -> viewModel.extractZipItem(item) },
                        onImportFilesClick = { importFilesLauncher.launch(arrayOf("*/*")) },
                        onQuickLinkSafFolder = { sub ->
                            safFolderLauncher.launch(viewModel.buildSafSubfolderIntent(sub))
                        },
                        onPickCustomSafFolder = {
                            safFolderLauncher.launch(UsbStorageClient.buildGrantInternalStorageTreeIntent(context))
                        },
                        onOpenProperties = { item -> viewModel.openPropertiesForItem(item) },
                        onDismissProperties = { viewModel.dismissProperties() },
                        onShareSelectedItems = { shareSelectedFiles() },
                        onToggleShowHiddenFiles = { viewModel.toggleShowHiddenFiles() },
                        mountedRemovableVolumes = mountedRemovableVolumes,
                        favoriteBookmarks = favoriteBookmarks,
                        isCurrentFolderBookmarked = isCurrentFolderBookmarked,
                        canCreateEncryptedFolderHere = viewModel.canCreateEncryptedFolderHere(),
                        onRequestAllFilesAccess = { launchAllFilesAccessSettings() },
                        onOpenLocalQuickFolder = { sub, label -> viewModel.openLocalQuickFolder(sub, label) },
                        onOpenMountedVolume = { vol, inNewTab -> viewModel.openMountedVolume(vol, inNewTab) },
                        onToggleBookmarkCurrentFolder = { viewModel.toggleBookmarkForCurrentFolder() },
                        onOpenBookmark = { bm -> viewModel.openBookmark(bm) },
                        onRemoveBookmark = { id -> viewModel.removeBookmark(id) },
                        onCreateEncryptedFolder = { name, pass, rememberPw, target ->
                            viewModel.createEncryptedFolder(name, pass, rememberPw, target)
                        },
                        onMoveItemsToVault = { items -> viewModel.startMoveItemsToVault(items) },
                        onOpenArchiveItem = { item -> viewModel.openArchiveItem(item) },
                        onCreateArchive = { opts -> viewModel.createArchiveFromSelection(opts) },
                        discoveredVaults = discoveredVaults,
                        vaultStorageTargets = vaultStorageTargets,
                        onOpenVault = { loc -> viewModel.openDiscoveredVault(loc) },
                        onRefreshVaults = { viewModel.refreshDiscoveredVaults() },
                        confirmBeforeDelete = appSettings.confirmBeforeDelete,
                        showFileDetails = appSettings.showFileDetails,
                        autoFullscreenFolders = appSettings.autoFullscreenFolders,
                        onOpenSettings = { viewModel.openSettings() }
                    )
                }
            }

            // Global modals for Vault unlock, Move-to-Vault picker, Encrypt-originals confirmation, and In-App Folder/Multi-File Picker
            vaultUnlockPrompt?.let { prompt ->
                UnlockVaultPasswordDialog(
                    state = prompt,
                    onDismiss = { viewModel.dismissVaultUnlockPrompt() },
                    onSubmitPassword = { pw, rememberPw -> viewModel.submitVaultUnlockPassword(pw, rememberPw) },
                    onUnlockWithSavedPassword = { viewModel.unlockVaultWithSavedPassword() },
                    onForgetSavedPassword = { viewModel.forgetSavedVaultPassword() }
                )
            }

            moveToVaultPicker?.let { picker ->
                MoveToVaultPickerDialog(
                    state = picker,
                    storageTargets = vaultStorageTargets,
                    onSelectVault = { loc -> viewModel.selectVaultForMove(loc) },
                    onCreateNewVaultAndMove = { name, pw, rememberPw, target ->
                        viewModel.createVaultAndMovePending(name, pw, rememberPw, target)
                    },
                    onDismiss = { viewModel.dismissMoveToVaultPicker() }
                )
            }

            pendingVaultEncryptConfirm?.let { confirmState ->
                EncryptOriginalsChoiceDialog(
                    state = confirmState,
                    onKeepOriginals = { viewModel.confirmPendingVaultEncryption(deleteOriginals = false) },
                    onDeleteOriginals = { viewModel.confirmPendingVaultEncryption(deleteOriginals = true) },
                    onDismiss = { viewModel.dismissPendingVaultEncryption() }
                )
            }

            inAppPickerState?.let { picker ->
                InAppFolderPickerDialog(
                    state = picker,
                    localRootPath = viewModel.localRootPath,
                    mountedVolumes = mountedRemovableVolumes,
                    safStorageSources = savedSources,
                    onNavigateDir = { path, displayName -> viewModel.navigateInAppPicker(path, displayName) },
                    onNavigateUp = { viewModel.navigateUpInAppPicker() },
                    onSwitchVolume = { root, label, safId -> viewModel.switchInAppPickerVolume(root, label, safId) },
                    onCreateFolder = { name -> viewModel.createFolderInAppPicker(name) },
                    onToggleFile = { path -> viewModel.toggleInAppPickerFile(path) },
                    onConfirm = { viewModel.confirmInAppPicker() },
                    onDismiss = { viewModel.dismissInAppPicker() }
                )
            }
}

private tailrec fun Context?.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
