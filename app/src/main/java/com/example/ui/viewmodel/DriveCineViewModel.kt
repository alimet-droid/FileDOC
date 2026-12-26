package com.example.ui.viewmodel

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.core.content.FileProvider
import com.example.BuildConfig
import com.example.data.auth.BiometricAuthHelper
import com.example.data.auth.DriveAuthManager
import com.example.data.auth.DriveAuthOutcome
import com.example.data.cache.PlaybackPrefsStore
import com.example.data.cache.SlideshowPlan
import com.example.data.cache.ThumbnailBatchEvent
import com.example.data.cache.ThumbnailBatchProgress
import com.example.data.cache.ThumbnailBatchTarget
import com.example.data.cache.ThumbnailPrefetchCoordinator
import com.example.data.cache.VideoScrubPreviewSession
import com.example.data.cache.VideoThumbnailEngine
import com.example.data.documents.OfficeDocumentCodec
import com.example.data.model.AppAppearanceSettings
import com.example.data.model.AppLanguage
import com.example.data.model.AppThemePreset
import com.example.data.model.BrowserTab
import com.example.data.model.ClipboardMode
import com.example.data.model.DocumentKind
import com.example.data.model.DriveDocument
import com.example.data.model.DriveFolder
import com.example.data.model.DriveImage
import com.example.data.model.DriveSubtitle
import com.example.data.model.DriveUser
import com.example.data.model.DriveVideo
import com.example.data.model.FavoriteFolderBookmark
import com.example.data.model.FileClipboardState
import com.example.data.model.FileFilterMode
import com.example.data.model.FileManagerItem
import com.example.data.model.FileManagerTab
import com.example.data.model.FileTransferProgress
import com.example.data.model.FolderBreadcrumb
import com.example.data.model.FolderCoverState
import com.example.data.model.ItemPropertiesInfo
import com.example.data.model.LocalStorageStats
import com.example.data.model.ManagedItemKind
import com.example.data.model.MediaFileClassifier
import com.example.data.model.MediaSourceConfig
import com.example.data.model.MediaSourceType
import com.example.data.model.MountedStorageVolume
import com.example.data.model.SortOrder
import com.example.data.model.ThumbnailSource
import com.example.data.model.ThumbnailState
import com.example.data.network.DriveNetworkModule
import com.example.data.network.ExternalVideoStreamRegistry
import com.example.data.network.LocalVideoProxyServer
import com.example.data.repository.DriveApiException
import com.example.data.repository.DriveRepository
import com.example.data.repository.FolderCoverMedia
import com.example.data.repository.SessionExpiredException
import com.example.data.sources.ArchiveCompressionLevel
import com.example.data.sources.ArchiveEngine
import com.example.data.sources.ArchiveFormat
import com.example.data.sources.ArchivePasswordRequiredException
import com.example.data.sources.EncryptedFolderEngine
import com.example.data.sources.FileTransferEngine
import com.example.data.sources.HttpSourceCredentialRegistry
import com.example.data.sources.LocalDeviceStorageClient
import com.example.data.sources.SmbMediaRegistry
import com.example.data.sources.SmbNasClient
import com.example.data.sources.UnlockedVaultSession
import com.example.data.sources.UsbStorageClient
import com.example.data.sources.VaultEntryRecord
import com.example.data.sources.VaultLocation
import com.example.data.sources.VaultWrongPasswordException
import com.example.data.sources.WebDavHttpClient
import com.example.data.sources.usb.DirectUsbDeviceUi
import com.example.data.sources.usb.DirectUsbDiskClient
import com.example.data.sources.usb.DirectUsbMediaRegistry
import com.example.data.sources.usb.EncryptedDiskPasswordStore
import com.example.data.sources.usb.UsbDiskPartition
import com.example.ui.screens.DocumentEditorSessionState
import com.google.android.gms.auth.api.identity.AuthorizationResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

sealed interface AuthUiState {
    data class SignedOut(
        val errorMessage: String? = null,
        val actionUrl: String? = null
    ) : AuthUiState
    data object Authorizing : AuthUiState
    data class SignedIn(
        val user: DriveUser,
        val isGoogleDriveConnected: Boolean = true
    ) : AuthUiState
}

data class DriveAuthErrorDialogState(
    val message: String,
    val statusCode: Int? = null,
    val packageName: String = "",
    val signingSha1: String? = null
)

data class BrowserUiState(
    val activeTab: BrowserTab = BrowserTab.FOLDERS,
    val activeSourceId: String = MediaSourceConfig.LOCAL_DEVICE_ID,
    val activeSourceType: MediaSourceType = MediaSourceType.LOCAL_DEVICE_STORAGE,
    val activeSourceName: String = "Dahili Depolama",
    val isActiveSourceWritable: Boolean = true,
    val breadcrumbs: List<FolderBreadcrumb> = listOf(
        FolderBreadcrumb("", "Dahili Depolama")
    ),
    val folders: List<DriveFolder> = emptyList(),
    val videos: List<DriveVideo> = emptyList(),
    val images: List<DriveImage> = emptyList(),
    val documents: List<DriveDocument> = emptyList(),
    val fileFilterMode: FileFilterMode = FileFilterMode.ALL,
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val nextPageToken: String? = null,
    val errorMessage: String? = null,
    val searchQuery: String = "",
    val isSearchActive: Boolean = false,
    val thumbCacheSizeBytes: Long = 0L,
    val snackbarMessage: String? = null
) {
    val canCreateInCurrentFolder: Boolean
        get() {
            if (activeTab == BrowserTab.SOURCES ||
                activeTab == BrowserTab.ALL_VIDEOS ||
                activeTab == BrowserTab.ALL_IMAGES ||
                isSearchActive
            ) return false
            return when (activeSourceType) {
                MediaSourceType.LOCAL_DEVICE_STORAGE,
                MediaSourceType.WEBDAV,
                MediaSourceType.SMB_NAS,
                MediaSourceType.INTERNAL_STORAGE,
                MediaSourceType.USB_STORAGE -> true
                MediaSourceType.USB_DIRECT_DISK -> isActiveSourceWritable
                MediaSourceType.GOOGLE_DRIVE,
                MediaSourceType.HTTP_SERVER -> false
            }
        }

    val canModifyItemsInCurrentView: Boolean
        get() {
            if (activeTab == BrowserTab.SOURCES) return false
            return when (activeSourceType) {
                MediaSourceType.LOCAL_DEVICE_STORAGE,
                MediaSourceType.WEBDAV,
                MediaSourceType.SMB_NAS,
                MediaSourceType.INTERNAL_STORAGE,
                MediaSourceType.USB_STORAGE -> true
                MediaSourceType.USB_DIRECT_DISK -> isActiveSourceWritable
                MediaSourceType.GOOGLE_DRIVE,
                MediaSourceType.HTTP_SERVER -> false
            }
        }
}

data class DirectoryScrollPosition(
    val firstVisibleItemIndex: Int = 0,
    val firstVisibleItemScrollOffset: Int = 0
)

data class PlayerSessionState(
    val queue: List<DriveVideo>,
    val currentIndex: Int
) {
    val currentVideo: DriveVideo
        get() = queue[currentIndex.coerceIn(queue.indices)]

    val hasPrevious: Boolean
        get() = currentIndex > 0

    val hasNext: Boolean
        get() = currentIndex < queue.lastIndex
}

data class ImageViewerSessionState(
    val images: List<DriveImage>,
    val currentIndex: Int
) {
    val currentImage: DriveImage
        get() = images[currentIndex.coerceIn(images.indices)]

    val hasPrevious: Boolean
        get() = currentIndex > 0

    val hasNext: Boolean
        get() = currentIndex < images.lastIndex
}

class DriveCineViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val authManager = DriveAuthManager(appContext)
    private val networkModule = DriveNetworkModule(
        tokenProvider = { authManager.getAccessToken() },
        tokenRefresher = { runBlocking { authManager.refreshAccessTokenSilently(force = true) } }
    )
    private val repository = DriveRepository(networkModule.driveApiService, networkModule.okHttpClient)
    private val webDavClient = WebDavHttpClient(networkModule.okHttpClient)
    private val smbNasClient = SmbNasClient()
    private val usbClient = UsbStorageClient(appContext)
    private val localClient = LocalDeviceStorageClient(appContext)
    private val directUsbClient = DirectUsbDiskClient(appContext)
    private val diskPasswordStore = EncryptedDiskPasswordStore(appContext)
    private val prefsStore = PlaybackPrefsStore(appContext)
    private val localVideoProxy = LocalVideoProxyServer(networkModule.okHttpClient)
    private val thumbnailEngine = VideoThumbnailEngine(
        context = appContext,
        okHttpClient = networkModule.okHttpClient,
        tokenProvider = { authManager.getAccessToken() }
    )
    private val fileTransferEngine = FileTransferEngine(
        localClient = localClient,
        usbClient = usbClient,
        driveRepository = repository,
        webDavClient = webDavClient,
        smbNasClient = smbNasClient,
        directUsbClient = directUsbClient,
        sourceResolver = { id -> findAllExternalSources().firstOrNull { it.id == id } }
    )
    private val vaultEngine = EncryptedFolderEngine(
        context = appContext,
        usbClient = usbClient,
        sourceResolver = { id -> findAllExternalSources().firstOrNull { it.id == id } }
    )
    private val archiveEngine = ArchiveEngine()

    val okHttpClient: OkHttpClient
        get() = networkModule.okHttpClient

    private val _authState = MutableStateFlow<AuthUiState>(
        AuthUiState.SignedIn(
            user = DriveUser(
                displayName = "Dahili Depolama",
                emailAddress = "Yerel, Ağ ve USB Dosya Yöneticisi",
                photoLink = null
            ),
            isGoogleDriveConnected = false
        )
    )
    val authState: StateFlow<AuthUiState> = _authState.asStateFlow()

    private val _pendingConsentResult = MutableStateFlow<AuthorizationResult?>(null)
    val pendingConsentResult: StateFlow<AuthorizationResult?> = _pendingConsentResult.asStateFlow()

    private val _isAuthorizingDrive = MutableStateFlow(false)
    val isAuthorizingDrive: StateFlow<Boolean> = _isAuthorizingDrive.asStateFlow()

    private val _driveAuthError = MutableStateFlow<DriveAuthErrorDialogState?>(null)
    val driveAuthError: StateFlow<DriveAuthErrorDialogState?> = _driveAuthError.asStateFlow()

    fun dismissDriveAuthError() {
        _driveAuthError.value = null
    }

    private val initialTabId = "tab_local_root"
    private val _tabs = MutableStateFlow(
        listOf(
            FileManagerTab(
                id = initialTabId,
                sourceId = MediaSourceConfig.LOCAL_DEVICE_ID,
                sourceType = MediaSourceType.LOCAL_DEVICE_STORAGE,
                sourceName = "Dahili Depolama",
                breadcrumbs = listOf(FolderBreadcrumb(localClient.rootPath, "Dahili Depolama"))
            )
        )
    )
    val tabs: StateFlow<List<FileManagerTab>> = _tabs.asStateFlow()

    private val _activeTabId = MutableStateFlow(initialTabId)
    val activeTabId: StateFlow<String> = _activeTabId.asStateFlow()

    private val _browserState = MutableStateFlow(
        BrowserUiState(
            activeTab = BrowserTab.FOLDERS,
            activeSourceId = MediaSourceConfig.LOCAL_DEVICE_ID,
            activeSourceType = MediaSourceType.LOCAL_DEVICE_STORAGE,
            activeSourceName = "Dahili Depolama",
            breadcrumbs = listOf(FolderBreadcrumb(localClient.rootPath, "Dahili Depolama"))
        )
    )
    val browserState: StateFlow<BrowserUiState> = _browserState.asStateFlow()

    private val _selectedItemKeys = MutableStateFlow<Set<String>>(emptySet())
    val selectedItemKeys: StateFlow<Set<String>> = _selectedItemKeys.asStateFlow()

    private val _isSelectionMode = MutableStateFlow(false)
    val isSelectionMode: StateFlow<Boolean> = _isSelectionMode.asStateFlow()

    private val _clipboard = MutableStateFlow<FileClipboardState?>(null)
    val clipboard: StateFlow<FileClipboardState?> = _clipboard.asStateFlow()

    private val _transferProgress = MutableStateFlow(FileTransferProgress())
    val transferProgress: StateFlow<FileTransferProgress> = _transferProgress.asStateFlow()

    private val _localStorageStats = MutableStateFlow(LocalStorageStats())
    val localStorageStats: StateFlow<LocalStorageStats> = _localStorageStats.asStateFlow()

    private val _mountedRemovableVolumes = MutableStateFlow<List<MountedStorageVolume>>(emptyList())
    val mountedRemovableVolumes: StateFlow<List<MountedStorageVolume>> = _mountedRemovableVolumes.asStateFlow()

    val favoriteBookmarks: StateFlow<List<FavoriteFolderBookmark>> = prefsStore.favoriteBookmarksFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList()
    )

    private val _vaultSession = MutableStateFlow<UnlockedVaultSession?>(null)
    val vaultSession: StateFlow<UnlockedVaultSession?> = _vaultSession.asStateFlow()

    private val _vaultThumbnails = MutableStateFlow<Map<String, VaultThumbInfo>>(emptyMap())
    val vaultThumbnails: StateFlow<Map<String, VaultThumbInfo>> = _vaultThumbnails.asStateFlow()

    private val _vaultUnlockPrompt = MutableStateFlow<VaultUnlockPromptState?>(null)
    val vaultUnlockPrompt: StateFlow<VaultUnlockPromptState?> = _vaultUnlockPrompt.asStateFlow()

    private val _moveToVaultPicker = MutableStateFlow<MoveToVaultPickerState?>(null)
    val moveToVaultPicker: StateFlow<MoveToVaultPickerState?> = _moveToVaultPicker.asStateFlow()

    private val _pendingVaultEncryptConfirm = MutableStateFlow<PendingVaultEncryptionConfirmState?>(null)
    val pendingVaultEncryptConfirm: StateFlow<PendingVaultEncryptionConfirmState?> = _pendingVaultEncryptConfirm.asStateFlow()

    private val _discoveredVaults = MutableStateFlow<List<VaultLocation>>(emptyList())
    val discoveredVaults: StateFlow<List<VaultLocation>> = _discoveredVaults.asStateFlow()

    private val _archiveSession = MutableStateFlow<ArchiveViewerSessionState?>(null)
    val archiveSession: StateFlow<ArchiveViewerSessionState?> = _archiveSession.asStateFlow()

    private val _inAppPickerState = MutableStateFlow<InAppFolderPickerState?>(null)
    val inAppPickerState: StateFlow<InAppFolderPickerState?> = _inAppPickerState.asStateFlow()

    private val _itemProperties = MutableStateFlow<ItemPropertiesInfo?>(null)
    val itemProperties: StateFlow<ItemPropertiesInfo?> = _itemProperties.asStateFlow()

    private val _thumbnailStates = MutableStateFlow<Map<String, ThumbnailState>>(emptyMap())
    val thumbnailStates: StateFlow<Map<String, ThumbnailState>> = _thumbnailStates.asStateFlow()

    private val _folderCoverStates = MutableStateFlow<Map<String, FolderCoverState>>(emptyMap())
    val folderCoverStates: StateFlow<Map<String, FolderCoverState>> = _folderCoverStates.asStateFlow()

    private val _playerSession = MutableStateFlow<PlayerSessionState?>(null)
    val playerSession: StateFlow<PlayerSessionState?> = _playerSession.asStateFlow()

    private val _imageSession = MutableStateFlow<ImageViewerSessionState?>(null)
    val imageSession: StateFlow<ImageViewerSessionState?> = _imageSession.asStateFlow()

    private val _documentSession = MutableStateFlow<DocumentEditorSessionState?>(null)
    val documentSession: StateFlow<DocumentEditorSessionState?> = _documentSession.asStateFlow()

    private val _isSettingsOpen = MutableStateFlow(false)
    val isSettingsOpen: StateFlow<Boolean> = _isSettingsOpen.asStateFlow()

    val appSettings: StateFlow<AppAppearanceSettings> = prefsStore.appSettingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = AppAppearanceSettings()
    )

    val isGridView: StateFlow<Boolean> = prefsStore.isGridViewFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = true
    )

    val gridColumns: StateFlow<Int> = prefsStore.gridColumnsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = PlaybackPrefsStore.DEFAULT_GRID_COLUMNS
    )

    val vaultGalleryView: StateFlow<Boolean> = prefsStore.vaultGalleryViewFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = true
    )

    val vaultGridColumns: StateFlow<Int> = prefsStore.vaultGridColumnsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = 3
    )

    val useExternalPlayer: StateFlow<Boolean> = prefsStore.useExternalPlayerFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = false
    )

    val playerVolume: StateFlow<Float> = prefsStore.playerVolumeFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = PlaybackPrefsStore.DEFAULT_PLAYER_VOLUME
    )

    val videoThumbnailSeconds: StateFlow<Int> = prefsStore.videoThumbnailSecondsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = PlaybackPrefsStore.DEFAULT_THUMB_CAPTURE_SECONDS
    )

    val showHiddenFiles: StateFlow<Boolean> = prefsStore.showHiddenFilesFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = false
    )

    val slideshowPlan: StateFlow<SlideshowPlan> = prefsStore.slideshowPlanFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SlideshowPlan()
    )

    val sortOrder: StateFlow<SortOrder> = prefsStore.sortOrderFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SortOrder.MODIFIED_DESC
    )

    val savedSources: StateFlow<List<MediaSourceConfig>> = prefsStore.savedSourcesFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList()
    )

    private val _directUsbDevices = MutableStateFlow<List<DirectUsbDeviceUi>>(emptyList())
    val directUsbDevices: StateFlow<List<DirectUsbDeviceUi>> = _directUsbDevices.asStateFlow()

    private val _mountedDirectUsbSources = MutableStateFlow<List<MediaSourceConfig>>(emptyList())
    val mountedDirectUsbSources: StateFlow<List<MediaSourceConfig>> = _mountedDirectUsbSources.asStateFlow()

    private val _savedUsbPasswordKeys = MutableStateFlow<Set<String>>(diskPasswordStore.getAllSavedKeys())
    val savedUsbPasswordKeys: StateFlow<Set<String>> = _savedUsbPasswordKeys.asStateFlow()

    val savedPositions: StateFlow<Map<String, Long>> = prefsStore.playbackPositionsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyMap()
    )

    val batchThumbProgress: StateFlow<ThumbnailBatchProgress> = ThumbnailPrefetchCoordinator.progress

    private var listingJob: Job? = null
    private var searchDebounceJob: Job? = null
    private var transferJob: Job? = null
    private val activeThumbnailJobs = ConcurrentHashMap<String, Job>()
    private val activeFolderCoverJobs = ConcurrentHashMap<String, Job>()
    private val activeVaultThumbJobs = ConcurrentHashMap<String, Job>()
    private val directoryScrollPositions = ConcurrentHashMap<String, DirectoryScrollPosition>()
    private val folderPeekSemaphore = Semaphore(permits = 6)
    private val vaultThumbSemaphore = Semaphore(permits = 3)
    private var vaultBackgroundDecryptJob: Job? = null

    // Snapshot of the current non-Drive folder contents for instant client-side search filtering
    private var lastNonDriveFolders: List<DriveFolder> = emptyList()
    private var lastNonDriveVideos: List<DriveVideo> = emptyList()
    private var lastNonDriveImages: List<DriveImage> = emptyList()
    private var lastNonDriveDocuments: List<DriveDocument> = emptyList()

    init {
        ExternalVideoStreamRegistry.configureClient(networkModule.okHttpClient)
        ThumbnailPrefetchCoordinator.configure(repository, thumbnailEngine)
        viewModelScope.launch {
            videoThumbnailSeconds.collect { sec ->
                thumbnailEngine.setPreferredCaptureSeconds(sec)
            }
        }
        observeBatchThumbnailEvents()
        observeSavedSources()
        refreshDirectUsbDevices()
        refreshCacheSize()
        refreshLocalStorageStats()
        loadCurrentView(reset = true)
    }

    private fun restorePersistedGoogleDriveSession() {
        if (!authManager.hasPersistedDriveSession()) return
        viewModelScope.launch {
            val freshToken = authManager.refreshAccessTokenSilently(force = false)
            if (!freshToken.isNullOrBlank() || !authManager.getAccessToken().isNullOrBlank()) {
                runCatching { repository.fetchCurrentUser() }.onSuccess { user ->
                    authManager.saveAuthorizedUser(user, authManager.getAccessToken())
                    _authState.value = AuthUiState.SignedIn(user = user, isGoogleDriveConnected = true)
                }
            }
        }
    }

    private fun observeSavedSources() {
        viewModelScope.launch {
            savedSources.collect { sources ->
                HttpSourceCredentialRegistry.syncSources(sources)
                SmbMediaRegistry.syncSources(sources)
            }
        }
    }

    private fun observeBatchThumbnailEvents() {
        viewModelScope.launch {
            ThumbnailPrefetchCoordinator.events.collect { event ->
                when (event) {
                    is ThumbnailBatchEvent.MediaThumbnailReady -> {
                        _thumbnailStates.update { it + (event.itemId to event.state) }
                        if (event.state.extractedDurationMillis != null || event.state.extractedHeight != null) {
                            _browserState.update { state ->
                                state.copy(
                                    videos = state.videos.map { item ->
                                        if (item.id == event.itemId) {
                                            item.copy(
                                                durationMillis = item.durationMillis ?: event.state.extractedDurationMillis,
                                                width = item.width ?: event.state.extractedWidth,
                                                height = item.height ?: event.state.extractedHeight
                                            )
                                        } else {
                                            item
                                        }
                                    }
                                )
                            }
                        }
                    }

                    is ThumbnailBatchEvent.FolderCoverReady -> {
                        _folderCoverStates.update { it + (event.folderId to event.coverState) }
                    }

                    is ThumbnailBatchEvent.Finished -> {
                        refreshCacheSize()
                        if (event.sessionExpired) {
                            viewModelScope.launch {
                                val refreshed = authManager.refreshAccessTokenSilently(force = true)
                                if (refreshed == null) {
                                    showMessage("Google Drive erişim anahtarı yenilenemedi. Kaynaklar'dan tekrar bağlanabilirsiniz.")
                                }
                            }
                        } else if (event.message.isNotBlank()) {
                            _browserState.update { it.copy(snackbarMessage = event.message) }
                        }
                    }
                }
            }
        }
    }

    fun enterWithExternalSourcesOnly() {
        _authState.value = AuthUiState.SignedIn(
            user = DriveUser(
                displayName = "Ağ ve USB Kaynakları",
                emailAddress = "Google Drive bağlı değil",
                photoLink = null
            ),
            isGoogleDriveConnected = false
        )
        _browserState.update {
            it.copy(
                activeTab = BrowserTab.SOURCES,
                isLoading = false,
                errorMessage = null
            )
        }
    }

    fun startGoogleDriveSignIn(activity: Activity) {
        val wasAlreadyInSourcesMode = (_authState.value as? AuthUiState.SignedIn)?.isGoogleDriveConnected == false
        viewModelScope.launch {
            _driveAuthError.value = null
            _isAuthorizingDrive.value = true
            if (!wasAlreadyInSourcesMode) {
                _authState.value = AuthUiState.Authorizing
            }
            when (val outcome = authManager.requestDriveAuthorization(activity)) {
                is DriveAuthOutcome.Authorized -> {
                    completeSignInWithCurrentToken(wasAlreadyInSourcesMode)
                }
                is DriveAuthOutcome.NeedsUserConsent -> {
                    _pendingConsentResult.value = outcome.authorizationResult
                }
                DriveAuthOutcome.Cancelled -> {
                    _isAuthorizingDrive.value = false
                    if (!wasAlreadyInSourcesMode) {
                        _authState.value = AuthUiState.SignedOut(null)
                    }
                }
                is DriveAuthOutcome.Failed -> {
                    _isAuthorizingDrive.value = false
                    if (wasAlreadyInSourcesMode) {
                        _driveAuthError.value = DriveAuthErrorDialogState(
                            message = outcome.message,
                            statusCode = outcome.statusCode,
                            packageName = authManager.getPackageName(),
                            signingSha1 = authManager.getAppSigningSha1()
                        )
                    } else {
                        _authState.value = AuthUiState.SignedOut(outcome.message)
                    }
                }
            }
        }
    }

    fun consumePendingConsent() {
        _pendingConsentResult.value = null
    }

    fun onAuthorizationIntentResult(activity: Activity?, resultCode: Int, data: Intent?) {
        val wasAlreadyInSourcesMode = (_authState.value as? AuthUiState.SignedIn)?.isGoogleDriveConnected == false
        viewModelScope.launch {
            when (val outcome = authManager.handleAuthorizationResultIntent(activity, resultCode, data)) {
                is DriveAuthOutcome.Authorized -> {
                    completeSignInWithCurrentToken(wasAlreadyInSourcesMode)
                }
                is DriveAuthOutcome.NeedsUserConsent -> {
                    _pendingConsentResult.value = outcome.authorizationResult
                }
                DriveAuthOutcome.Cancelled -> {
                    _isAuthorizingDrive.value = false
                    if (!wasAlreadyInSourcesMode) {
                        _authState.value = AuthUiState.SignedOut(null)
                    }
                }
                is DriveAuthOutcome.Failed -> {
                    _isAuthorizingDrive.value = false
                    if (wasAlreadyInSourcesMode) {
                        _driveAuthError.value = DriveAuthErrorDialogState(
                            message = outcome.message,
                            statusCode = outcome.statusCode,
                            packageName = authManager.getPackageName(),
                            signingSha1 = authManager.getAppSigningSha1()
                        )
                    } else {
                        _authState.value = AuthUiState.SignedOut(outcome.message)
                    }
                }
            }
        }
    }

    fun signInWithManualToken(rawToken: String) {
        val wasAlreadyInSourcesMode = (_authState.value as? AuthUiState.SignedIn)?.isGoogleDriveConnected == false
        val cleaned = rawToken.trim().removePrefix("Bearer ").trim()
        val isValidFormat = cleaned.length >= 16 &&
            cleaned.none { it.isWhitespace() || it.code < 33 || it.code > 126 }
        if (!isValidFormat) {
            val errMsg = "Geçerli bir Google OAuth 2.0 erişim anahtarı girin."
            if (wasAlreadyInSourcesMode) {
                showMessage(errMsg)
            } else {
                _authState.value = AuthUiState.SignedOut(errMsg)
            }
            return
        }
        viewModelScope.launch {
            _driveAuthError.value = null
            _isAuthorizingDrive.value = true
            if (!wasAlreadyInSourcesMode) {
                _authState.value = AuthUiState.Authorizing
            }
            authManager.setAccessToken(cleaned)
            completeSignInWithCurrentToken(wasAlreadyInSourcesMode)
        }
    }

    private suspend fun completeSignInWithCurrentToken(wasAlreadyInSourcesMode: Boolean = true) {
        try {
            val user = repository.fetchCurrentUser()
            authManager.saveAuthorizedUser(user, authManager.getAccessToken())
            _isAuthorizingDrive.value = false
            _driveAuthError.value = null
            _authState.value = AuthUiState.SignedIn(user = user, isGoogleDriveConnected = true)
            _browserState.update {
                it.copy(
                    activeTab = BrowserTab.FOLDERS,
                    activeSourceId = MediaSourceConfig.GOOGLE_DRIVE_ID,
                    activeSourceType = MediaSourceType.GOOGLE_DRIVE,
                    activeSourceName = "Google Drive",
                    breadcrumbs = listOf(FolderBreadcrumb(DriveRepository.ROOT_FOLDER_ID, "Drive'ım")),
                    isSearchActive = false,
                    searchQuery = "",
                    errorMessage = null
                )
            }
            syncActiveTabFromBrowserState()
            loadCurrentView(reset = true)
        } catch (_: SessionExpiredException) {
            authManager.clearTransientTokenOnly()
            _isAuthorizingDrive.value = false
            val msg = "Google Drive erişim anahtarı geçersiz veya süresi dolmuş. Lütfen tekrar bağlanın."
            if (wasAlreadyInSourcesMode) {
                _driveAuthError.value = DriveAuthErrorDialogState(
                    message = msg,
                    packageName = authManager.getPackageName(),
                    signingSha1 = authManager.getAppSigningSha1()
                )
            } else {
                _authState.value = AuthUiState.SignedOut(msg)
            }
        } catch (e: DriveApiException) {
            authManager.clearTransientTokenOnly()
            _isAuthorizingDrive.value = false
            val msg = e.message ?: "Google Drive hesabına bağlanılamadı."
            if (wasAlreadyInSourcesMode) {
                _driveAuthError.value = DriveAuthErrorDialogState(
                    message = msg,
                    packageName = authManager.getPackageName(),
                    signingSha1 = authManager.getAppSigningSha1()
                )
            } else {
                _authState.value = AuthUiState.SignedOut(msg, e.actionUrl)
            }
        } catch (e: Exception) {
            authManager.clearTransientTokenOnly()
            _isAuthorizingDrive.value = false
            val msg = e.localizedMessage ?: "Google Drive hesabına bağlanılamadı."
            if (wasAlreadyInSourcesMode) {
                _driveAuthError.value = DriveAuthErrorDialogState(
                    message = msg,
                    packageName = authManager.getPackageName(),
                    signingSha1 = authManager.getAppSigningSha1()
                )
            } else {
                _authState.value = AuthUiState.SignedOut(msg)
            }
        }
    }

    fun signOut() {
        listingJob?.cancel()
        cancelAllThumbnailJobs()
        stopGenerateAllThumbnails()
        clearSelection()
        localVideoProxy.clearStreams()
        ExternalVideoStreamRegistry.clearStreams()
        _playerSession.value = null
        _imageSession.value = null
        _authState.value = AuthUiState.SignedIn(
            user = DriveUser(
                displayName = "Dahili Depolama",
                emailAddress = "Yerel ve Bulut Dosya Yöneticisi",
                photoLink = null
            ),
            isGoogleDriveConnected = false
        )
        selectSource(MediaSourceConfig.LOCAL_DEVICE_ID)
        showMessage("Google Drive oturumu kapatıldı")
        viewModelScope.launch {
            authManager.clearSessionAndCredentials()
        }
    }

    private fun isGoogleDriveConnected(): Boolean {
        return (_authState.value as? AuthUiState.SignedIn)?.isGoogleDriveConnected == true
    }

    private fun findAllExternalSources(): List<MediaSourceConfig> {
        val localSource = MediaSourceConfig(
            id = MediaSourceConfig.LOCAL_DEVICE_ID,
            type = MediaSourceType.LOCAL_DEVICE_STORAGE,
            name = "Dahili Depolama",
            treeUri = localClient.rootPath
        )
        val mountedUsbConfigs = _mountedRemovableVolumes.value.map { vol ->
            MediaSourceConfig(
                id = vol.id,
                type = MediaSourceType.LOCAL_DEVICE_STORAGE,
                name = vol.name,
                treeUri = vol.rootPath
            )
        }
        return listOf(localSource) + mountedUsbConfigs + savedSources.value + _mountedDirectUsbSources.value
    }

    private fun findActiveExternalSource(): MediaSourceConfig? {
        val activeId = _browserState.value.activeSourceId
        if (activeId == MediaSourceConfig.GOOGLE_DRIVE_ID) return null
        return findAllExternalSources().firstOrNull { it.id == activeId }
    }

    private fun isSourceWritable(sourceId: String, type: MediaSourceType): Boolean {
        return when (type) {
            MediaSourceType.LOCAL_DEVICE_STORAGE,
            MediaSourceType.WEBDAV,
            MediaSourceType.SMB_NAS,
            MediaSourceType.INTERNAL_STORAGE,
            MediaSourceType.USB_STORAGE -> true
            MediaSourceType.USB_DIRECT_DISK -> directUsbClient.isWritable(sourceId)
            MediaSourceType.GOOGLE_DRIVE,
            MediaSourceType.HTTP_SERVER -> false
        }
    }

    fun selectSource(sourceId: String) {
        clearSelection()
        val effectiveId = if (sourceId == MediaSourceConfig.GOOGLE_DRIVE_ID) {
            MediaSourceConfig.LOCAL_DEVICE_ID
        } else {
            sourceId
        }
        val source = findAllExternalSources().firstOrNull { it.id == effectiveId } ?: return
        val rootFolderId = resolveRootFolderId(source)
        _browserState.update {
            it.copy(
                activeTab = BrowserTab.FOLDERS,
                activeSourceId = source.id,
                activeSourceType = source.type,
                activeSourceName = source.name,
                isActiveSourceWritable = isSourceWritable(source.id, source.type),
                breadcrumbs = listOf(FolderBreadcrumb(rootFolderId, source.name)),
                isSearchActive = false,
                searchQuery = "",
                errorMessage = null
            )
        }
        syncActiveTabFromBrowserState()
        loadCurrentView(reset = true)
    }

    private fun resolveRootFolderId(source: MediaSourceConfig): String {
        return when (source.type) {
            MediaSourceType.LOCAL_DEVICE_STORAGE -> source.treeUri.ifBlank { localClient.rootPath }
            MediaSourceType.WEBDAV, MediaSourceType.HTTP_SERVER -> source.baseUrl
            MediaSourceType.SMB_NAS -> ""
            MediaSourceType.INTERNAL_STORAGE, MediaSourceType.USB_STORAGE, MediaSourceType.USB_DIRECT_DISK -> source.treeUri
            MediaSourceType.GOOGLE_DRIVE -> DriveRepository.ROOT_FOLDER_ID
        }
    }

    suspend fun testSourceConnection(config: MediaSourceConfig): Result<String> {
        return when (config.type) {
            MediaSourceType.LOCAL_DEVICE_STORAGE -> Result.success("Dahili depolama hazır")
            MediaSourceType.WEBDAV, MediaSourceType.HTTP_SERVER -> webDavClient.testConnection(config)
            MediaSourceType.SMB_NAS -> smbNasClient.testConnection(config)
            MediaSourceType.INTERNAL_STORAGE, MediaSourceType.USB_STORAGE -> Result.success("Dahili depolama klasörü hazır")
            MediaSourceType.USB_DIRECT_DISK -> Result.success("USB disk hazır")
            MediaSourceType.GOOGLE_DRIVE -> Result.success("Google Drive")
        }
    }

    fun saveExternalSource(config: MediaSourceConfig, openImmediately: Boolean = true) {
        val cleaned = config.copy(
            id = config.id.ifBlank { "src_${UUID.randomUUID().toString().replace("-", "").take(12)}" },
            name = config.name.trim().ifBlank { config.subtitleLabel },
            baseUrl = config.baseUrl.trim(),
            host = config.host.trim(),
            shareName = config.shareName.trim(),
            domain = config.domain.trim(),
            username = config.username.trim()
        )
        viewModelScope.launch {
            val updated = savedSources.value.filterNot { it.id == cleaned.id } + cleaned
            prefsStore.saveMediaSources(updated)
            HttpSourceCredentialRegistry.syncSources(updated)
            SmbMediaRegistry.syncSources(updated)
            showMessage("${cleaned.name} bağlantısı kaydedildi")
            if (openImmediately) {
                clearSelection()
                val rootFolderId = resolveRootFolderId(cleaned)
                _browserState.update {
                    it.copy(
                        activeTab = BrowserTab.FOLDERS,
                        activeSourceId = cleaned.id,
                        activeSourceType = cleaned.type,
                        activeSourceName = cleaned.name,
                        isActiveSourceWritable = isSourceWritable(cleaned.id, cleaned.type),
                        breadcrumbs = listOf(FolderBreadcrumb(rootFolderId, cleaned.name)),
                        isSearchActive = false,
                        searchQuery = "",
                        errorMessage = null
                    )
                }
                syncActiveTabFromBrowserState()
                loadCurrentView(reset = true, explicitExternalSource = cleaned)
            }
        }
    }

    fun hasUsbTreePermission(treeUriString: String): Boolean {
        return usbClient.hasPersistedReadPermission(treeUriString)
    }

    fun addInternalStorageTreeUri(treeUri: Uri, intentFlags: Int = Intent.FLAG_GRANT_READ_URI_PERMISSION) {
        val persisted = usbClient.persistTreeReadPermission(treeUri, intentFlags)
        val displayName = usbClient.resolveTreeDisplayName(treeUri)
        val existing = savedSources.value.firstOrNull {
            (it.type == MediaSourceType.INTERNAL_STORAGE || it.type == MediaSourceType.USB_STORAGE) &&
                it.treeUri == treeUri.toString()
        }
        val config = existing ?: MediaSourceConfig(
            id = "local_${UUID.randomUUID().toString().replace("-", "").take(12)}",
            type = MediaSourceType.INTERNAL_STORAGE,
            name = displayName,
            treeUri = treeUri.toString()
        )
        viewModelScope.launch {
            val updated = savedSources.value.filterNot { it.id == config.id } + config
            prefsStore.saveMediaSources(updated)
            showMessage(
                if (persisted) {
                    "${config.name} dahili depolama klasörü eklendi"
                } else {
                    "${config.name} bağlandı (geçici erişim)"
                }
            )
            clearSelection()
            _browserState.update {
                it.copy(
                    activeTab = BrowserTab.FOLDERS,
                    activeSourceId = config.id,
                    activeSourceType = config.type,
                    activeSourceName = config.name,
                    isActiveSourceWritable = isSourceWritable(config.id, config.type),
                    breadcrumbs = listOf(FolderBreadcrumb(config.treeUri, config.name)),
                    isSearchActive = false,
                    searchQuery = "",
                    errorMessage = null
                )
            }
            syncActiveTabFromBrowserState()
            loadCurrentView(reset = true, explicitExternalSource = config)
        }
    }

    fun refreshDirectUsbDevices() {
        val attached = directUsbClient.listAttachedMassStorageDevices()
        val prevByName = _directUsbDevices.value.associateBy { it.deviceName }
        _directUsbDevices.value = attached.map { fresh ->
            val prev = prevByName[fresh.deviceName]
            if (prev != null && prev.hasHardwarePermission && fresh.hasHardwarePermission) {
                fresh.copy(partitions = prev.partitions, scanError = prev.scanError)
            } else {
                fresh
            }
        }

        // Auto-unmount sessions for physically unplugged USB devices
        val attachedNames = attached.map { it.deviceName }.toSet()
        DirectUsbMediaRegistry.getAllSessions()
            .filter { it.deviceName !in attachedNames }
            .forEach { stale ->
                unmountDirectUsbSource(stale.sourceId)
            }

        // Automatically scan partitions for devices that already have hardware permission
        _directUsbDevices.value
            .filter { it.hasHardwarePermission && it.partitions.isEmpty() && !it.isScanning }
            .forEach { dev -> scanDirectUsbDevice(dev.deviceName) }
    }

    fun scanDirectUsbDevice(deviceName: String) {
        viewModelScope.launch {
            _directUsbDevices.update { list ->
                list.map {
                    if (it.deviceName == deviceName) {
                        it.copy(isScanning = true, scanError = null)
                    } else it
                }
            }
            try {
                val partitions = directUsbClient.scanDevicePartitions(deviceName)
                _directUsbDevices.update { list ->
                    list.map {
                        if (it.deviceName == deviceName) {
                            it.copy(
                                hasHardwarePermission = true,
                                isScanning = false,
                                scanError = if (partitions.isEmpty()) "Disk bölümü bulunamadı." else null,
                                partitions = partitions
                            )
                        } else it
                    }
                }
            } catch (e: Exception) {
                _directUsbDevices.update { list ->
                    list.map {
                        if (it.deviceName == deviceName) {
                            it.copy(
                                isScanning = false,
                                scanError = e.localizedMessage ?: "USB disk taranamadı."
                            )
                        } else it
                    }
                }
            }
        }
    }

    fun getSavedUsbPassword(vendorId: Int, productId: Int, partition: UsbDiskPartition): String? {
        val key = com.example.data.sources.usb.EncryptedDiskPasswordStore.buildPartitionKey(vendorId, productId, partition)
        return diskPasswordStore.getPassword(key)
    }

    fun forgetSavedUsbPassword(vendorId: Int, productId: Int, partition: UsbDiskPartition) {
        val key = com.example.data.sources.usb.EncryptedDiskPasswordStore.buildPartitionKey(vendorId, productId, partition)
        diskPasswordStore.deletePassword(key)
        _savedUsbPasswordKeys.value = diskPasswordStore.getAllSavedKeys()
        showMessage("${partition.name} için kayıtlı parola silindi")
    }

    suspend fun unlockAndMountDirectUsbPartition(
        deviceName: String,
        partition: UsbDiskPartition,
        password: String?,
        rememberPassword: Boolean = true
    ): Result<String> {
        return try {
            val (config, rootDirId) = directUsbClient.unlockAndMountPartition(
                deviceName = deviceName,
                partition = partition,
                password = password
            )
            val usbDev = _directUsbDevices.value.firstOrNull { it.deviceName == deviceName }
            if (usbDev != null && partition.requiresPassword) {
                val key = com.example.data.sources.usb.EncryptedDiskPasswordStore.buildPartitionKey(
                    vendorId = usbDev.vendorId,
                    productId = usbDev.productId,
                    partition = partition
                )
                if (rememberPassword && !password.isNullOrEmpty()) {
                    diskPasswordStore.savePassword(key, password)
                } else if (!rememberPassword) {
                    diskPasswordStore.deletePassword(key)
                }
                _savedUsbPasswordKeys.value = diskPasswordStore.getAllSavedKeys()
            }
            _mountedDirectUsbSources.update { current ->
                current.filterNot { it.id == config.id } + config
            }
            val writableNow = directUsbClient.isWritable(config.id)
            val modeSuffix = if (writableNow) "Okuma/Yazma" else "Salt Okunur"
            clearSelection()
            _browserState.update {
                it.copy(
                    activeTab = BrowserTab.FOLDERS,
                    activeSourceId = config.id,
                    activeSourceType = MediaSourceType.USB_DIRECT_DISK,
                    activeSourceName = config.name,
                    isActiveSourceWritable = writableNow,
                    breadcrumbs = listOf(FolderBreadcrumb(rootDirId, config.name)),
                    isSearchActive = false,
                    searchQuery = "",
                    errorMessage = null,
                    snackbarMessage = "${config.name} (${config.shareName} • $modeSuffix) açıldı"
                )
            }
            syncActiveTabFromBrowserState()
            loadCurrentView(reset = true, explicitExternalSource = config)
            Result.success("${config.name} açıldı")
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun unmountDirectUsbSource(sourceId: String) {
        DirectUsbMediaRegistry.removeSession(sourceId)
        val removed = _mountedDirectUsbSources.value.firstOrNull { it.id == sourceId }
        _mountedDirectUsbSources.update { it.filterNot { src -> src.id == sourceId } }
        if (_browserState.value.activeSourceId == sourceId) {
            selectSource(MediaSourceConfig.LOCAL_DEVICE_ID)
        }
        if (removed != null) {
            showMessage("${removed.name} kilitlendi ve bağlantısı kapatıldı")
        }
    }

    fun openPickedNativeMedia(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val (videos, images) = usbClient.resolvePickedMedia(uris)
        when {
            videos.isNotEmpty() -> {
                _playerSession.value = PlayerSessionState(queue = videos, currentIndex = 0)
            }
            images.isNotEmpty() -> {
                _imageSession.value = ImageViewerSessionState(images = images, currentIndex = 0)
            }
            else -> {
                showMessage("Seçilen dosyalar desteklenen video veya resim formatında değil.")
            }
        }
    }

    fun deleteExternalSource(sourceId: String) {
        viewModelScope.launch {
            val target = savedSources.value.firstOrNull { it.id == sourceId }
            if (target?.type == MediaSourceType.INTERNAL_STORAGE || target?.type == MediaSourceType.USB_STORAGE) {
                usbClient.releasePersistedPermission(target.treeUri)
            }
            val updated = savedSources.value.filterNot { it.id == sourceId }
            prefsStore.saveMediaSources(updated)
            HttpSourceCredentialRegistry.syncSources(updated)
            SmbMediaRegistry.syncSources(updated)

            if (_browserState.value.activeSourceId == sourceId) {
                selectSource(MediaSourceConfig.LOCAL_DEVICE_ID)
            }
            if (target != null) {
                showMessage("${target.name} kaldırıldı")
            }
        }
    }

    fun selectTab(tab: BrowserTab) {
        val current = _browserState.value
        if (tab == BrowserTab.SOURCES) {
            clearSelection()
            _browserState.update {
                it.copy(
                    activeTab = BrowserTab.SOURCES,
                    isSearchActive = false,
                    searchQuery = "",
                    errorMessage = null
                )
            }
            refreshDiscoveredVaults()
            return
        }

        if (tab == BrowserTab.ALL_VIDEOS || tab == BrowserTab.ALL_IMAGES) {
            clearSelection()
            val tabTitle = if (tab == BrowserTab.ALL_VIDEOS) "Videolar" else "Resimler"
            val rootPath = localClient.rootPath
            _browserState.update {
                it.copy(
                    activeTab = tab,
                    activeSourceId = MediaSourceConfig.LOCAL_DEVICE_ID,
                    activeSourceType = MediaSourceType.LOCAL_DEVICE_STORAGE,
                    activeSourceName = "Dahili Depolama",
                    isActiveSourceWritable = true,
                    breadcrumbs = listOf(FolderBreadcrumb(rootPath, tabTitle)),
                    fileFilterMode = FileFilterMode.ALL,
                    isSearchActive = false,
                    searchQuery = "",
                    errorMessage = null
                )
            }
            loadCurrentView(reset = true)
            return
        }

        // FOLDERS tab: open Internal Storage folders (or restore active folder tab)
        if (current.activeTab != BrowserTab.FOLDERS) {
            val active = _tabs.value.firstOrNull {
                it.id == _activeTabId.value && it.sourceId != MediaSourceConfig.GOOGLE_DRIVE_ID
            }
            if (active != null) {
                switchTab(active.id)
                return
            }
            selectSource(MediaSourceConfig.LOCAL_DEVICE_ID)
            return
        }
        val external = findActiveExternalSource()
        if (external != null) {
            if (current.activeTab == BrowserTab.FOLDERS &&
                external.id == MediaSourceConfig.LOCAL_DEVICE_ID &&
                !current.isSearchActive &&
                current.breadcrumbs.size <= 1
            ) {
                return
            }
            selectSource(MediaSourceConfig.LOCAL_DEVICE_ID)
        } else {
            selectSource(MediaSourceConfig.LOCAL_DEVICE_ID)
        }
    }

    fun openFolder(folder: DriveFolder) {
        val state = _browserState.value
        if (folder.isEncryptedVault) {
            openVaultLocation(
                VaultLocation(
                    id = folder.id,
                    name = folder.name,
                    sourceId = state.activeSourceId,
                    sourceType = state.activeSourceType,
                    folderPathOrUri = folder.id,
                    storageLabel = state.activeSourceName
                )
            )
            return
        }
        if (state.activeSourceType == MediaSourceType.USB_STORAGE ||
            state.activeSourceType == MediaSourceType.INTERNAL_STORAGE
        ) {
            val activeSource = findActiveExternalSource()
            if (activeSource != null) {
                viewModelScope.launch {
                    val isSafVault = withContext(Dispatchers.IO) {
                        vaultEngine.isSafFolderVault(activeSource, folder.id)
                    }
                    if (isSafVault) {
                        openVaultLocation(
                            VaultLocation(
                                id = folder.id,
                                name = folder.name,
                                sourceId = activeSource.id,
                                sourceType = activeSource.type,
                                folderPathOrUri = folder.id,
                                storageLabel = activeSource.name
                            )
                        )
                    } else {
                        navigateIntoStandardFolder(folder)
                    }
                }
                return
            }
        }
        navigateIntoStandardFolder(folder)
    }

    private fun navigateIntoStandardFolder(folder: DriveFolder) {
        clearSelection()
        _browserState.update { state ->
            state.copy(
                activeTab = if (state.activeTab == BrowserTab.ALL_VIDEOS || state.activeTab == BrowserTab.ALL_IMAGES) {
                    BrowserTab.FOLDERS
                } else {
                    state.activeTab
                },
                breadcrumbs = state.breadcrumbs + FolderBreadcrumb(folder.id, folder.name),
                isSearchActive = false,
                searchQuery = "",
                errorMessage = null
            )
        }
        syncActiveTabFromBrowserState()
        loadCurrentView(reset = true)
    }

    fun navigateToBreadcrumb(index: Int) {
        val current = _browserState.value.breadcrumbs
        if (index !in current.indices || index == current.lastIndex) return
        clearSelection()
        _browserState.update {
            it.copy(
                breadcrumbs = current.take(index + 1),
                errorMessage = null
            )
        }
        syncActiveTabFromBrowserState()
        loadCurrentView(reset = true)
    }

    fun navigateUpFolder(): Boolean {
        if (_isSelectionMode.value) {
            clearSelection()
            return true
        }
        val current = _browserState.value
        if (current.isSearchActive) {
            closeSearch()
            return true
        }
        if (current.breadcrumbs.size > 1) {
            _browserState.update {
                it.copy(
                    breadcrumbs = it.breadcrumbs.dropLast(1),
                    errorMessage = null
                )
            }
            syncActiveTabFromBrowserState()
            loadCurrentView(reset = true)
            return true
        }
        return false
    }

    fun toggleSearch(active: Boolean) {
        if (!active) {
            closeSearch()
        } else {
            _browserState.update { it.copy(isSearchActive = true) }
        }
    }

    private fun closeSearch() {
        searchDebounceJob?.cancel()
        val hadQuery = _browserState.value.searchQuery.isNotBlank()
        _browserState.update { it.copy(isSearchActive = false, searchQuery = "") }
        if (hadQuery) {
            val activeExternal = findActiveExternalSource()
            if (activeExternal != null) {
                _browserState.update {
                    it.copy(
                        folders = lastNonDriveFolders,
                        videos = lastNonDriveVideos,
                        images = lastNonDriveImages,
                        documents = lastNonDriveDocuments
                    )
                }
            } else {
                loadCurrentView(reset = true)
            }
        }
    }

    fun updateSearchQuery(query: String) {
        _browserState.update { it.copy(searchQuery = query) }
        val activeExternal = findActiveExternalSource()
        if (activeExternal != null) {
            val q = query.trim()
            val currentTab = _browserState.value.activeTab
            if (activeExternal.type == MediaSourceType.LOCAL_DEVICE_STORAGE && currentTab == BrowserTab.FOLDERS) {
                searchDebounceJob?.cancel()
                if (q.isEmpty()) {
                    _browserState.update {
                        it.copy(
                            folders = lastNonDriveFolders,
                            videos = lastNonDriveVideos,
                            images = lastNonDriveImages,
                            documents = lastNonDriveDocuments
                        )
                    }
                    return
                }
                val currentPath = _browserState.value.breadcrumbs.lastOrNull()?.id.orEmpty()
                    .ifBlank { activeExternal.treeUri.ifBlank { localClient.rootPath } }
                searchDebounceJob = viewModelScope.launch {
                    delay(260L)
                    runCatching {
                        localClient.searchRecursive(
                            directoryPath = currentPath,
                            query = q,
                            sortOrder = sortOrder.value,
                            showHidden = showHiddenFiles.value,
                            sourceId = activeExternal.id
                        )
                    }.onSuccess { result ->
                        _browserState.update {
                            it.copy(
                                folders = result.folders,
                                videos = result.videos,
                                images = result.images,
                                documents = result.documents
                            )
                        }
                    }
                }
                return
            }

            val lower = q.lowercase()
            _browserState.update {
                if (lower.isEmpty()) {
                    it.copy(
                        folders = lastNonDriveFolders,
                        videos = lastNonDriveVideos,
                        images = lastNonDriveImages,
                        documents = lastNonDriveDocuments
                    )
                } else {
                    it.copy(
                        folders = lastNonDriveFolders.filter { f -> f.name.lowercase().contains(lower) },
                        videos = lastNonDriveVideos.filter { v -> v.name.lowercase().contains(lower) },
                        images = lastNonDriveImages.filter { i -> i.name.lowercase().contains(lower) },
                        documents = lastNonDriveDocuments.filter { d -> d.name.lowercase().contains(lower) }
                    )
                }
            }
            return
        }
        searchDebounceJob?.cancel()
        searchDebounceJob = viewModelScope.launch {
            delay(380L)
            loadCurrentView(reset = true)
        }
    }

    fun setFileFilterMode(mode: FileFilterMode) {
        _browserState.update { it.copy(fileFilterMode = mode) }
        syncActiveTabFromBrowserState()
    }

    fun toggleShowHiddenFiles() {
        viewModelScope.launch {
            val next = !showHiddenFiles.value
            prefsStore.setShowHiddenFiles(next)
            showMessage(if (next) "Gizli dosyalar gösteriliyor" else "Gizli dosyalar gizlendi")
            if (_browserState.value.activeSourceType == MediaSourceType.LOCAL_DEVICE_STORAGE) {
                loadCurrentView(reset = true)
            }
        }
    }

    fun setSortOrder(order: SortOrder) {
        viewModelScope.launch {
            prefsStore.setSortOrder(order)
            if (_browserState.value.activeTab != BrowserTab.SOURCES) {
                loadCurrentView(reset = true, overrideSort = order)
            }
        }
    }

    fun toggleLayoutMode() {
        viewModelScope.launch {
            prefsStore.setGridView(!isGridView.value)
        }
    }

    fun setGridView(isGrid: Boolean) {
        viewModelScope.launch {
            prefsStore.setGridView(isGrid)
        }
    }

    fun setGridColumns(columns: Int) {
        viewModelScope.launch {
            prefsStore.setGridColumns(columns)
            if (!isGridView.value) {
                prefsStore.setGridView(true)
            }
        }
    }

    fun setUseExternalPlayer(useExternal: Boolean) {
        viewModelScope.launch {
            prefsStore.setUseExternalPlayer(useExternal)
        }
    }

    fun openSettings() {
        _isSettingsOpen.value = true
    }

    fun closeSettings() {
        _isSettingsOpen.value = false
    }

    fun setAppTheme(theme: AppThemePreset) {
        viewModelScope.launch {
            prefsStore.setAppTheme(theme)
        }
    }

    fun setAppLanguage(language: AppLanguage) {
        viewModelScope.launch {
            prefsStore.setAppLanguage(language)
        }
    }

    fun setFontScale(scale: Float) {
        viewModelScope.launch {
            prefsStore.setFontScale(scale)
        }
    }

    fun setCompactMode(enabled: Boolean) {
        viewModelScope.launch {
            prefsStore.setCompactMode(enabled)
        }
    }

    fun setConfirmBeforeDelete(enabled: Boolean) {
        viewModelScope.launch {
            prefsStore.setConfirmBeforeDelete(enabled)
        }
    }

    fun setShowFileDetails(enabled: Boolean) {
        viewModelScope.launch {
            prefsStore.setShowFileDetails(enabled)
        }
    }

    fun setAutoResumePlayback(enabled: Boolean) {
        viewModelScope.launch {
            prefsStore.setAutoResumePlayback(enabled)
        }
    }

    fun setKeepScreenOn(enabled: Boolean) {
        viewModelScope.launch {
            prefsStore.setKeepScreenOn(enabled)
        }
    }

    fun setAutoFullscreenFolders(enabled: Boolean) {
        viewModelScope.launch {
            prefsStore.setAutoFullscreenFolders(enabled)
        }
    }

    fun setShowHiddenFiles(showHidden: Boolean) {
        viewModelScope.launch {
            prefsStore.setShowHiddenFiles(showHidden)
            if (_browserState.value.activeSourceType == MediaSourceType.LOCAL_DEVICE_STORAGE) {
                loadCurrentView(reset = true)
            }
        }
    }

    fun resetAppSettings() {
        viewModelScope.launch {
            prefsStore.resetAppSettings()
            if (_browserState.value.activeSourceType == MediaSourceType.LOCAL_DEVICE_STORAGE) {
                loadCurrentView(reset = true)
            }
        }
    }

    fun setPlayerVolume(volume: Float) {
        viewModelScope.launch {
            prefsStore.setPlayerVolume(volume.coerceIn(0f, 1f))
        }
    }

    fun getSavedScrollPosition(locationKey: String): DirectoryScrollPosition {
        if (locationKey.isBlank()) return DirectoryScrollPosition()
        return directoryScrollPositions[locationKey] ?: DirectoryScrollPosition()
    }

    fun saveScrollPosition(locationKey: String, index: Int, offset: Int) {
        if (locationKey.isBlank()) return
        directoryScrollPositions[locationKey] = DirectoryScrollPosition(
            firstVisibleItemIndex = index.coerceAtLeast(0),
            firstVisibleItemScrollOffset = offset.coerceAtLeast(0)
        )
    }

    fun setVideoThumbnailSeconds(seconds: Int) {
        val clamped = seconds.coerceIn(0, PlaybackPrefsStore.MAX_THUMB_CAPTURE_SECONDS)
        if (clamped == videoThumbnailSeconds.value && clamped == thumbnailEngine.getPreferredCaptureSeconds()) {
            return
        }
        viewModelScope.launch {
            stopGenerateAllThumbnails()
            cancelAllThumbnailJobs()
            thumbnailEngine.setPreferredCaptureSeconds(clamped)
            prefsStore.setVideoThumbnailSeconds(clamped)
            thumbnailEngine.clearVideoFrameCache()

            // Reset video thumbnails & video folder covers so visible cards immediately re-extract from the new second
            val currentVideoIds = _browserState.value.videos.mapTo(mutableSetOf()) { it.id }
            val currentImageIds = _browserState.value.images.mapTo(mutableSetOf()) { it.id }
            _thumbnailStates.update { existing ->
                existing.filterKeys { key -> key in currentImageIds && key !in currentVideoIds }
            }
            _folderCoverStates.update { existing ->
                existing.filterValues { state -> state is FolderCoverState.Ready && !state.isFromVideo }
            }
            refreshCacheSize()

            val label = if (clamped == 0) {
                "Otomatik (0. saniye)"
            } else {
                "$clamped. saniye"
            }
            _browserState.update {
                it.copy(snackbarMessage = "Video önizleme başlangıcı: $label")
            }
        }
    }

    fun refresh() {
        if (_browserState.value.activeTab != BrowserTab.SOURCES) {
            loadCurrentView(reset = true)
        }
    }

    fun loadNextPage() {
        val state = _browserState.value
        if (state.isLoading || state.isLoadingMore || state.nextPageToken.isNullOrBlank()) return
        loadCurrentView(reset = false)
    }

    fun startGenerateAllThumbnails() {
        val state = _browserState.value
        val externalSource = findActiveExternalSource()
        val displayName = when {
            state.isSearchActive && state.searchQuery.isNotBlank() -> "\"${state.searchQuery.trim()}\""
            else -> state.breadcrumbs.lastOrNull()?.name ?: state.activeSourceName
        }

        val peeker: (suspend (String) -> FolderCoverMedia?)? = externalSource?.let { src ->
            { folderId: String ->
                when (src.type) {
                    MediaSourceType.LOCAL_DEVICE_STORAGE -> localClient.peekFirstMedia(folderId)
                    MediaSourceType.WEBDAV, MediaSourceType.HTTP_SERVER -> webDavClient.peekFirstMedia(src, folderId)
                    MediaSourceType.SMB_NAS -> smbNasClient.peekFirstMedia(src, folderId)
                    MediaSourceType.INTERNAL_STORAGE, MediaSourceType.USB_STORAGE -> usbClient.peekFirstMedia(src, folderId)
                    MediaSourceType.USB_DIRECT_DISK -> directUsbClient.peekFirstMedia(src, folderId)
                    MediaSourceType.GOOGLE_DRIVE -> repository.peekFirstMediaInFolder(folderId)
                }
            }
        }

        val target = ThumbnailBatchTarget(
            displayName = displayName,
            activeTab = state.activeTab,
            folderId = state.breadcrumbs.lastOrNull()?.id ?: localClient.rootPath,
            isRootSharedTab = false,
            searchQuery = if (state.isSearchActive && state.searchQuery.isNotBlank()) state.searchQuery else null,
            sortOrder = sortOrder.value,
            initialFolders = state.folders,
            initialVideos = state.videos,
            initialImages = state.images,
            initialNextPageToken = state.nextPageToken,
            isGoogleDriveSource = false,
            folderCoverPeeker = peeker
        )
        ThumbnailPrefetchCoordinator.configure(repository, thumbnailEngine)
        ThumbnailPrefetchCoordinator.start(appContext, target)
    }

    fun stopGenerateAllThumbnails() {
        ThumbnailPrefetchCoordinator.stop(appContext)
    }

    private fun loadCurrentView(
        reset: Boolean,
        overrideSort: SortOrder? = null,
        explicitExternalSource: MediaSourceConfig? = null
    ) {
        listingJob?.cancel()
        val state = _browserState.value
        if (state.activeTab == BrowserTab.SOURCES) return

        val activeSort = overrideSort ?: sortOrder.value
        val pageToken = if (reset) null else state.nextPageToken
        val externalSource = explicitExternalSource ?: findActiveExternalSource()

        listingJob = viewModelScope.launch {
            _browserState.update {
                it.copy(
                    isLoading = reset,
                    isLoadingMore = !reset,
                    errorMessage = null
                )
            }
            try {
                val result = if (externalSource != null) {
                    val currentPath = state.breadcrumbs.lastOrNull()?.id.orEmpty()
                    when (externalSource.type) {
                        MediaSourceType.LOCAL_DEVICE_STORAGE -> {
                            refreshLocalStorageStats()
                            val fallbackRoot = externalSource.treeUri.ifBlank { localClient.rootPath }
                            when (state.activeTab) {
                                BrowserTab.ALL_VIDEOS -> localClient.listAllVideos(
                                    directoryPath = fallbackRoot,
                                    sortOrder = activeSort,
                                    showHidden = showHiddenFiles.value,
                                    sourceId = externalSource.id
                                )
                                BrowserTab.ALL_IMAGES -> localClient.listAllImages(
                                    directoryPath = fallbackRoot,
                                    sortOrder = activeSort,
                                    showHidden = showHiddenFiles.value,
                                    sourceId = externalSource.id
                                )
                                else -> localClient.listDirectory(
                                    directoryPath = currentPath.ifBlank { fallbackRoot },
                                    sortOrder = activeSort,
                                    showHidden = showHiddenFiles.value,
                                    sourceId = externalSource.id
                                )
                            }
                        }
                        MediaSourceType.WEBDAV, MediaSourceType.HTTP_SERVER -> {
                            webDavClient.listDirectory(externalSource, currentPath, activeSort)
                        }
                        MediaSourceType.SMB_NAS -> {
                            smbNasClient.listDirectory(externalSource, currentPath, activeSort)
                        }
                        MediaSourceType.INTERNAL_STORAGE, MediaSourceType.USB_STORAGE -> {
                            usbClient.listDirectory(externalSource, currentPath, activeSort)
                        }
                        MediaSourceType.USB_DIRECT_DISK -> {
                            directUsbClient.listDirectory(externalSource, currentPath, activeSort)
                        }
                        MediaSourceType.GOOGLE_DRIVE -> {
                            localClient.listDirectory(
                                directoryPath = localClient.rootPath,
                                sortOrder = activeSort,
                                showHidden = showHiddenFiles.value,
                                sourceId = MediaSourceConfig.LOCAL_DEVICE_ID
                            )
                        }
                    }
                } else {
                    refreshLocalStorageStats()
                    when (state.activeTab) {
                        BrowserTab.ALL_VIDEOS -> localClient.listAllVideos(
                            directoryPath = localClient.rootPath,
                            sortOrder = activeSort,
                            showHidden = showHiddenFiles.value,
                            sourceId = MediaSourceConfig.LOCAL_DEVICE_ID
                        )
                        BrowserTab.ALL_IMAGES -> localClient.listAllImages(
                            directoryPath = localClient.rootPath,
                            sortOrder = activeSort,
                            showHidden = showHiddenFiles.value,
                            sourceId = MediaSourceConfig.LOCAL_DEVICE_ID
                        )
                        else -> localClient.listDirectory(
                            directoryPath = localClient.rootPath,
                            sortOrder = activeSort,
                            showHidden = showHiddenFiles.value,
                            sourceId = MediaSourceConfig.LOCAL_DEVICE_ID
                        )
                    }
                }

                if (externalSource != null) {
                    lastNonDriveFolders = if (reset) result.folders else (lastNonDriveFolders + result.folders).distinctBy { it.id }
                    lastNonDriveVideos = if (reset) result.videos else (lastNonDriveVideos + result.videos).distinctBy { it.id }
                    lastNonDriveImages = if (reset) result.images else (lastNonDriveImages + result.images).distinctBy { it.id }
                    lastNonDriveDocuments = if (reset) result.documents else (lastNonDriveDocuments + result.documents).distinctBy { it.id }
                }

                // Pre-populate already disk-cached thumbnails immediately
                val cachedUpdates = mutableMapOf<String, ThumbnailState>()
                result.videos.forEach { video ->
                    thumbnailEngine.getCachedThumbnail(video.id)?.let { cached ->
                        cachedUpdates[video.id] = cached
                    }
                }
                result.images.forEach { image ->
                    thumbnailEngine.getCachedImageThumbnail(image.id)?.let { cached ->
                        cachedUpdates[image.id] = cached
                    }
                }
                if (cachedUpdates.isNotEmpty()) {
                    _thumbnailStates.update { existing -> existing + cachedUpdates }
                }

                _browserState.update { current ->
                    current.copy(
                        isActiveSourceWritable = isSourceWritable(current.activeSourceId, current.activeSourceType),
                        folders = if (reset) result.folders else (current.folders + result.folders).distinctBy { it.id },
                        videos = if (reset) result.videos else (current.videos + result.videos).distinctBy { it.id },
                        images = if (reset) result.images else (current.images + result.images).distinctBy { it.id },
                        documents = if (reset) result.documents else (current.documents + result.documents).distinctBy { it.id },
                        nextPageToken = result.nextPageToken,
                        isLoading = false,
                        isLoadingMore = false,
                        errorMessage = null
                    )
                }
            } catch (_: SessionExpiredException) {
                val refreshed = authManager.refreshAccessTokenSilently(force = true)
                if (!refreshed.isNullOrBlank()) {
                    loadCurrentView(reset = reset)
                } else {
                    _browserState.update {
                        it.copy(
                            isLoading = false,
                            isLoadingMore = false,
                            errorMessage = "Google Drive oturumu yenilenemedi. Kaynaklar sekmesinden tekrar bağlanabilirsiniz."
                        )
                    }
                }
            } catch (e: Exception) {
                val message = e.localizedMessage ?: "İçerik yüklenemedi."
                _browserState.update {
                    if (reset) {
                        it.copy(
                            isLoading = false,
                            isLoadingMore = false,
                            errorMessage = message
                        )
                    } else {
                        it.copy(
                            isLoading = false,
                            isLoadingMore = false,
                            snackbarMessage = message
                        )
                    }
                }
            }
        }
    }

    fun ensureFolderCover(folder: DriveFolder) {
        val current = _folderCoverStates.value[folder.id]
        if (current is FolderCoverState.Ready || current is FolderCoverState.Loading || current is FolderCoverState.Empty) {
            return
        }
        if (activeFolderCoverJobs[folder.id]?.isActive == true) return
        val externalSource = findActiveExternalSource()

        val job = viewModelScope.launch {
            _folderCoverStates.update { it + (folder.id to FolderCoverState.Loading) }
            val coverState = folderPeekSemaphore.withPermit {
                val media = when (externalSource?.type) {
                    MediaSourceType.LOCAL_DEVICE_STORAGE -> localClient.peekFirstMedia(folder.id)
                    MediaSourceType.WEBDAV, MediaSourceType.HTTP_SERVER -> webDavClient.peekFirstMedia(externalSource, folder.id)
                    MediaSourceType.SMB_NAS -> smbNasClient.peekFirstMedia(externalSource, folder.id)
                    MediaSourceType.INTERNAL_STORAGE, MediaSourceType.USB_STORAGE -> usbClient.peekFirstMedia(externalSource, folder.id)
                    MediaSourceType.USB_DIRECT_DISK -> directUsbClient.peekFirstMedia(externalSource, folder.id)
                    else -> repository.peekFirstMediaInFolder(folder.id)
                }
                when (media) {
                    is FolderCoverMedia.Video -> {
                        val thumb = thumbnailEngine.loadOrExtractThumbnail(media.video)
                        if (thumb is ThumbnailState.Ready) {
                            _thumbnailStates.update { it + (media.video.id to thumb) }
                            FolderCoverState.Ready(thumb.localFilePath, isFromVideo = true)
                        } else {
                            FolderCoverState.Empty
                        }
                    }
                    is FolderCoverMedia.Image -> {
                        val thumb = thumbnailEngine.loadOrFetchImageThumbnail(media.image)
                        if (thumb is ThumbnailState.Ready) {
                            _thumbnailStates.update { it + (media.image.id to thumb) }
                            FolderCoverState.Ready(thumb.localFilePath, isFromVideo = false)
                        } else {
                            FolderCoverState.Empty
                        }
                    }
                    null -> FolderCoverState.Empty
                }
            }
            _folderCoverStates.update { it + (folder.id to coverState) }
            if (coverState is FolderCoverState.Ready) {
                refreshCacheSize()
            }
            activeFolderCoverJobs.remove(folder.id)
        }
        activeFolderCoverJobs[folder.id] = job
    }

    fun ensureThumbnail(video: DriveVideo, forceExtractFrame: Boolean = false) {
        val currentState = _thumbnailStates.value[video.id]
        if (!forceExtractFrame && (currentState is ThumbnailState.Ready || currentState is ThumbnailState.Loading)) {
            return
        }
        if (activeThumbnailJobs[video.id]?.isActive == true && !forceExtractFrame) {
            return
        }

        val job = viewModelScope.launch {
            _thumbnailStates.update { it + (video.id to ThumbnailState.Loading) }
            val result = thumbnailEngine.loadOrExtractThumbnail(video, forceExtractFrame)
            _thumbnailStates.update { it + (video.id to result) }

            if (result is ThumbnailState.Ready &&
                (result.extractedDurationMillis != null || result.extractedHeight != null)
            ) {
                _browserState.update { state ->
                    state.copy(
                        videos = state.videos.map { item ->
                            if (item.id == video.id) {
                                item.copy(
                                    durationMillis = item.durationMillis ?: result.extractedDurationMillis,
                                    width = item.width ?: result.extractedWidth,
                                    height = item.height ?: result.extractedHeight
                                )
                            } else {
                                item
                            }
                        }
                    )
                }
                refreshCacheSize()
            }
            activeThumbnailJobs.remove(video.id)
        }
        activeThumbnailJobs[video.id] = job
    }

    fun ensureImageThumbnail(image: DriveImage) {
        val currentState = _thumbnailStates.value[image.id]
        if (currentState is ThumbnailState.Ready || currentState is ThumbnailState.Loading) {
            return
        }
        if (activeThumbnailJobs[image.id]?.isActive == true) {
            return
        }

        val job = viewModelScope.launch {
            _thumbnailStates.update { it + (image.id to ThumbnailState.Loading) }
            val result = thumbnailEngine.loadOrFetchImageThumbnail(image)
            _thumbnailStates.update { it + (image.id to result) }
            if (result is ThumbnailState.Ready) {
                refreshCacheSize()
            }
            activeThumbnailJobs.remove(image.id)
        }
        activeThumbnailJobs[image.id] = job
    }

    fun createScrubPreviewSession(video: DriveVideo): VideoScrubPreviewSession? {
        return thumbnailEngine.createScrubPreviewSession(video)
    }

    suspend fun loadSubtitlesForVideo(video: DriveVideo): List<DriveSubtitle> {
        val source = findAllExternalSources().firstOrNull { it.id == video.sourceId }
        return when (source?.type) {
            MediaSourceType.LOCAL_DEVICE_STORAGE -> localClient.listSubtitlesForVideo(video)
            MediaSourceType.WEBDAV, MediaSourceType.HTTP_SERVER -> webDavClient.listSubtitlesForVideo(source, video)
            MediaSourceType.SMB_NAS -> smbNasClient.listSubtitlesForVideo(source, video)
            MediaSourceType.INTERNAL_STORAGE, MediaSourceType.USB_STORAGE -> usbClient.listSubtitlesForVideo(source, video)
            MediaSourceType.USB_DIRECT_DISK -> directUsbClient.listSubtitlesForVideo(source, video)
            else -> repository.listSubtitlesForVideo(video)
        }
    }

    fun createExternalPlayerUri(video: DriveVideo): Uri? {
        if (video.streamUrl.startsWith("file://", ignoreCase = true)) {
            val filePath = Uri.parse(video.streamUrl).path
            if (!filePath.isNullOrBlank()) {
                return runCatching { localClient.getContentUriForFile(File(filePath)) }.getOrNull()
            }
        }
        // USB SAF URIs and SMB ContentProvider URIs are already native content:// URIs
        if (video.isLocalContentUri) {
            return Uri.parse(video.streamUrl)
        }
        ExternalVideoStreamRegistry.configureClient(networkModule.okHttpClient)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ExternalVideoStreamRegistry.registerVideo(video)
        } else {
            localVideoProxy.registerVideo(video)?.let { Uri.parse(it) }
        }
    }

    fun updateSlideshowPlan(plan: SlideshowPlan) {
        viewModelScope.launch {
            prefsStore.setSlideshowPlan(plan)
        }
    }

    fun showMessage(message: String) {
        _browserState.update { it.copy(snackbarMessage = message) }
    }

    fun openVideoPlayer(video: DriveVideo) {
        val currentVideos = _browserState.value.videos
        val queue = if (currentVideos.any { it.id == video.id }) currentVideos else listOf(video)
        val index = queue.indexOfFirst { it.id == video.id }.coerceAtLeast(0)
        _playerSession.value = PlayerSessionState(queue = queue, currentIndex = index)
    }

    fun selectQueueIndex(index: Int) {
        val current = _playerSession.value ?: return
        if (index !in current.queue.indices) return
        val target = current.queue[index]
        val targetNativeId = target.nativeId.orEmpty()
        if (targetNativeId.startsWith(VAULT_ENTRY_PREFIX) && target.customStreamUrl.isNullOrBlank()) {
            decryptVaultVideoAndSelectQueueIndex(index, targetNativeId.removePrefix(VAULT_ENTRY_PREFIX))
            return
        }
        _playerSession.update { session ->
            if (session == null || index !in session.queue.indices) session
            else session.copy(currentIndex = index)
        }
        preDecryptAdjacentVaultVideo(index + 1)
    }

    fun playNextInQueue() {
        val current = _playerSession.value ?: return
        if (!current.hasNext) return
        selectQueueIndex(current.currentIndex + 1)
    }

    fun playPreviousInQueue() {
        val current = _playerSession.value ?: return
        if (!current.hasPrevious) return
        selectQueueIndex(current.currentIndex - 1)
    }

    fun closeVideoPlayer() {
        _playerSession.value = null
    }

    fun openImageViewer(image: DriveImage) {
        val currentImages = _browserState.value.images
        val list = if (currentImages.any { it.id == image.id }) currentImages else listOf(image)
        val index = list.indexOfFirst { it.id == image.id }.coerceAtLeast(0)
        _imageSession.value = ImageViewerSessionState(images = list, currentIndex = index)
    }

    fun selectImageIndex(index: Int) {
        _imageSession.update { session ->
            if (session == null || index !in session.images.indices) session
            else session.copy(currentIndex = index)
        }
        val current = _imageSession.value ?: return
        val target = current.images.getOrNull(index) ?: return
        val targetNativeId = target.nativeId.orEmpty()
        if (targetNativeId.startsWith(VAULT_ENTRY_PREFIX) && target.customMediaUrl.isNullOrBlank()) {
            val entryId = targetNativeId.removePrefix(VAULT_ENTRY_PREFIX)
            viewModelScope.launch {
                val file = ensureVaultEntryDecryptedForPreview(entryId) ?: return@launch
                updateVaultImageInSession(entryId, file)
            }
        }
    }

    fun closeImageViewer() {
        _imageSession.value = null
    }

    // --- Document Viewer, Editor & File Manager Operations ---

    fun openDocument(doc: DriveDocument) {
        if (archiveEngine.detectFormat(doc.name) != null) {
            openArchiveItem(buildManagedItemFromDocument(doc))
            return
        }
        _documentSession.value = DocumentEditorSessionState(document = doc, isLoading = true)
        loadDocumentSessionBytes(doc)
    }

    fun retryLoadDocument() {
        val current = _documentSession.value ?: return
        _documentSession.value = current.copy(isLoading = true, errorMessage = null)
        loadDocumentSessionBytes(current.document)
    }

    fun closeDocumentViewer() {
        _documentSession.value = null
    }

    fun consumeDocumentStatus() {
        _documentSession.update { it?.copy(statusMessage = null) }
    }

    private fun resolveTempPreviewFile(path: String): File {
        val candidate = File(path).canonicalFile
        val cacheRoot = appContext.cacheDir.canonicalFile
        val allowedDirs = listOf(
            File(cacheRoot, "vault_preview").canonicalPath,
            File(cacheRoot, "archive_preview").canonicalPath,
            File(cacheRoot, "doc_cache").canonicalPath
        )
        val permitted = allowedDirs.any { root ->
            candidate.path == root || candidate.path.startsWith(root + File.separator)
        }
        if (!permitted || !candidate.isFile) {
            throw IOException("Geçici önizleme dosyasına erişilemedi.")
        }
        return candidate
    }

    private fun resolveDirectLocalDocumentFile(doc: DriveDocument): File? {
        val targetId = doc.remotePathOrUrl ?: doc.id
        if (targetId.isBlank()) return null
        return when (doc.sourceId) {
            MediaSourceConfig.TEMP_PREVIEW_ID -> runCatching { resolveTempPreviewFile(targetId) }.getOrNull()
            MediaSourceConfig.LOCAL_DEVICE_ID -> runCatching {
                val f = localClient.resolveSafeDir(targetId)
                if (f.isFile) f else null
            }.getOrNull() ?: runCatching { resolveTempPreviewFile(targetId) }.getOrNull()
            else -> null
        }
    }

    private fun loadDocumentSessionBytes(doc: DriveDocument) {
        viewModelScope.launch {
            try {
                // Fast zero-copy path for local/vault PDF & Audio files (avoids RAM OOM on large PDFs/MP3s)
                val directLocalFile = withContext(Dispatchers.IO) { resolveDirectLocalDocumentFile(doc) }
                if (directLocalFile != null && (doc.kind == DocumentKind.PDF || doc.kind == DocumentKind.AUDIO)) {
                    _documentSession.value = DocumentEditorSessionState(
                        document = doc,
                        isLoading = false,
                        localCacheFilePath = directLocalFile.absolutePath,
                        rawBytesSize = directLocalFile.length()
                    )
                    return@launch
                }

                // Stream-based copy for large remote/SAF PDF & Audio files directly into doc_cache
                val bytes = readBytesForDocument(doc)
                val cacheFile = if (directLocalFile != null) directLocalFile else writeDocumentToCacheFile(doc, bytes)

                val effectiveKind = withContext(Dispatchers.Default) {
                    OfficeDocumentCodec.sniffDocumentKind(bytes, doc.kind)
                }
                val resolvedDoc = if (effectiveKind != doc.kind) doc.copy(kind = effectiveKind) else doc

                val nextState = withContext(Dispatchers.Default) {
                    when (effectiveKind) {
                        DocumentKind.PDF, DocumentKind.AUDIO -> {
                            DocumentEditorSessionState(
                                document = resolvedDoc,
                                isLoading = false,
                                localCacheFilePath = cacheFile.absolutePath,
                                rawBytesSize = bytes.size.toLong()
                            )
                        }
                        DocumentKind.DOCX -> {
                            val text = OfficeDocumentCodec.extractDocxText(bytes)
                            DocumentEditorSessionState(
                                document = resolvedDoc,
                                isLoading = false,
                                initialText = text,
                                localCacheFilePath = cacheFile.absolutePath,
                                originalDocxBytes = bytes,
                                rawBytesSize = bytes.size.toLong()
                            )
                        }
                        DocumentKind.DOC -> {
                            val text = OfficeDocumentCodec.extractDocText(bytes)
                            DocumentEditorSessionState(
                                document = resolvedDoc,
                                isLoading = false,
                                initialText = text,
                                localCacheFilePath = cacheFile.absolutePath,
                                rawBytesSize = bytes.size.toLong()
                            )
                        }
                        DocumentKind.RTF -> {
                            val text = OfficeDocumentCodec.extractRtfText(bytes)
                            DocumentEditorSessionState(
                                document = resolvedDoc,
                                isLoading = false,
                                initialText = text,
                                localCacheFilePath = cacheFile.absolutePath,
                                rawBytesSize = bytes.size.toLong()
                            )
                        }
                        DocumentKind.ODT -> {
                            val text = OfficeDocumentCodec.extractOdtText(bytes)
                            DocumentEditorSessionState(
                                document = resolvedDoc,
                                isLoading = false,
                                initialText = text,
                                localCacheFilePath = cacheFile.absolutePath,
                                rawBytesSize = bytes.size.toLong()
                            )
                        }
                        DocumentKind.EPUB -> {
                            val text = OfficeDocumentCodec.extractEpubText(bytes)
                            DocumentEditorSessionState(
                                document = resolvedDoc,
                                isLoading = false,
                                initialText = text,
                                localCacheFilePath = cacheFile.absolutePath,
                                rawBytesSize = bytes.size.toLong()
                            )
                        }
                        DocumentKind.XLSX -> {
                            val sheets = OfficeDocumentCodec.parseXlsxSheets(bytes)
                            DocumentEditorSessionState(
                                document = resolvedDoc,
                                isLoading = false,
                                localCacheFilePath = cacheFile.absolutePath,
                                spreadsheetSheets = sheets,
                                rawBytesSize = bytes.size.toLong()
                            )
                        }
                        DocumentKind.PPTX -> {
                            val slides = OfficeDocumentCodec.parsePptxSlides(bytes)
                            DocumentEditorSessionState(
                                document = resolvedDoc,
                                isLoading = false,
                                localCacheFilePath = cacheFile.absolutePath,
                                presentationSlides = slides,
                                rawBytesSize = bytes.size.toLong()
                            )
                        }
                        DocumentKind.TEXT, DocumentKind.MARKDOWN, DocumentKind.CODE, DocumentKind.CSV -> {
                            val text = OfficeDocumentCodec.decodeTextSmart(bytes)
                            DocumentEditorSessionState(
                                document = resolvedDoc,
                                isLoading = false,
                                initialText = text,
                                localCacheFilePath = cacheFile.absolutePath,
                                rawBytesSize = bytes.size.toLong()
                            )
                        }
                        else -> {
                            DocumentEditorSessionState(
                                document = resolvedDoc,
                                isLoading = false,
                                localCacheFilePath = cacheFile.absolutePath,
                                rawBytesSize = bytes.size.toLong()
                            )
                        }
                    }
                }
                _documentSession.value = nextState
            } catch (e: Exception) {
                _documentSession.update { cur ->
                    cur?.copy(
                        isLoading = false,
                        errorMessage = e.localizedMessage ?: "Döküman açılamadı."
                    )
                }
            }
        }
    }

    suspend fun saveActiveDocumentText(editedText: String): Result<String> {
        val session = _documentSession.value
            ?: return Result.failure(IOException("Aktif döküman bulunamadı."))
        val doc = session.document
        _documentSession.update { it?.copy(isSaving = true) }
        return try {
            val encodedBytes = withContext(Dispatchers.Default) {
                if (doc.kind == DocumentKind.DOCX) {
                    OfficeDocumentCodec.writeDocxBytes(editedText, session.originalDocxBytes)
                } else {
                    editedText.toByteArray(Charsets.UTF_8)
                }
            }
            val updatedDoc = writeBytesForDocument(doc, encodedBytes)
            val cacheFile = writeDocumentToCacheFile(updatedDoc, encodedBytes)
            _documentSession.update {
                it?.copy(
                    document = updatedDoc,
                    isSaving = false,
                    initialText = editedText,
                    localCacheFilePath = cacheFile.absolutePath,
                    originalDocxBytes = if (updatedDoc.kind == DocumentKind.DOCX) encodedBytes else it.originalDocxBytes,
                    rawBytesSize = encodedBytes.size.toLong()
                )
            }
            refresh()
            Result.success("${updatedDoc.name} kaydedildi")
        } catch (e: Exception) {
            _documentSession.update { it?.copy(isSaving = false) }
            Result.failure(e)
        }
    }

    suspend fun exportActiveDocumentToUri(targetUri: Uri, editedText: String?): Result<String> {
        val session = _documentSession.value
            ?: return Result.failure(IOException("Aktif döküman bulunamadı."))
        val doc = session.document
        return withContext(Dispatchers.IO) {
            runCatching {
                val bytes = when {
                    editedText != null && doc.kind == DocumentKind.DOCX ->
                        OfficeDocumentCodec.writeDocxBytes(editedText, session.originalDocxBytes)
                    editedText != null -> editedText.toByteArray(Charsets.UTF_8)
                    session.localCacheFilePath != null -> File(session.localCacheFilePath).readBytes()
                    else -> readBytesForDocument(doc)
                }
                appContext.contentResolver.openOutputStream(targetUri, "wt")?.use { it.write(bytes) }
                    ?: throw IOException("Hedef dosyaya yazılamadı.")
                "${doc.name} dışa aktarıldı"
            }
        }
    }

    suspend fun prepareDocumentContentUri(doc: DriveDocument, editedText: String? = null): Result<Uri> {
        return withContext(Dispatchers.IO) {
            runCatching {
                val session = _documentSession.value?.takeIf { it.document.id == doc.id }
                val bytes = when {
                    editedText != null && doc.kind == DocumentKind.DOCX ->
                        OfficeDocumentCodec.writeDocxBytes(editedText, session?.originalDocxBytes)
                    editedText != null -> editedText.toByteArray(Charsets.UTF_8)
                    session?.localCacheFilePath != null && File(session.localCacheFilePath).exists() ->
                        File(session.localCacheFilePath).readBytes()
                    else -> readBytesForDocument(doc)
                }
                val cacheFile = writeDocumentToCacheFile(doc, bytes)
                FileProvider.getUriForFile(
                    appContext,
                    "${BuildConfig.APPLICATION_ID}.fileprovider",
                    cacheFile
                )
            }
        }
    }

    fun createNewDocument(fileName: String, extension: String) {
        val state = _browserState.value
        val parentId = state.breadcrumbs.lastOrNull()?.id.orEmpty()
        val source = findActiveExternalSource()
        val mime = MediaFileClassifier.guessMimeType(fileName, "text/plain")
        viewModelScope.launch {
            try {
                val initialBytes = if (extension.equals("docx", ignoreCase = true)) {
                    OfficeDocumentCodec.writeDocxBytes("")
                } else {
                    ByteArray(0)
                }
                val createdDoc = when (source?.type) {
                    MediaSourceType.LOCAL_DEVICE_STORAGE ->
                        localClient.createDocument(parentId.ifBlank { localClient.rootPath }, fileName, initialBytes, mime)
                    MediaSourceType.WEBDAV -> webDavClient.createDocument(source, parentId, fileName, initialBytes, mime)
                    MediaSourceType.SMB_NAS -> smbNasClient.createDocument(source, parentId, fileName, initialBytes, mime)
                    MediaSourceType.INTERNAL_STORAGE, MediaSourceType.USB_STORAGE ->
                        usbClient.createDocument(source, parentId, fileName, mime, initialBytes)
                    MediaSourceType.USB_DIRECT_DISK ->
                        directUsbClient.createDocument(source, parentId, fileName, initialBytes, mime)
                    null, MediaSourceType.GOOGLE_DRIVE ->
                        repository.createDocument(parentId.ifBlank { DriveRepository.ROOT_FOLDER_ID }, fileName, initialBytes, mime)
                    else -> throw IOException("Bu kaynak salt okunurdur.")
                }
                showMessage("$fileName oluşturuldu")
                refresh()
                openDocument(createdDoc)
            } catch (e: Exception) {
                showMessage(e.localizedMessage ?: "Döküman oluşturulamadı.")
            }
        }
    }

    fun createNewFolder(folderName: String) {
        val state = _browserState.value
        val parentId = state.breadcrumbs.lastOrNull()?.id.orEmpty()
        val source = findActiveExternalSource()
        viewModelScope.launch {
            try {
                when (source?.type) {
                    MediaSourceType.LOCAL_DEVICE_STORAGE ->
                        localClient.createFolder(parentId.ifBlank { localClient.rootPath }, folderName)
                    MediaSourceType.WEBDAV -> webDavClient.createFolder(source, parentId, folderName)
                    MediaSourceType.SMB_NAS -> smbNasClient.createFolder(source, parentId, folderName)
                    MediaSourceType.INTERNAL_STORAGE, MediaSourceType.USB_STORAGE ->
                        usbClient.createFolder(source, parentId, folderName)
                    MediaSourceType.USB_DIRECT_DISK ->
                        directUsbClient.createFolder(source, parentId, folderName)
                    null, MediaSourceType.GOOGLE_DRIVE ->
                        repository.createFolder(parentId.ifBlank { DriveRepository.ROOT_FOLDER_ID }, folderName)
                    else -> throw IOException("Bu kaynak salt okunurdur.")
                }
                showMessage("$folderName klasörü oluşturuldu")
                refresh()
            } catch (e: Exception) {
                showMessage(e.localizedMessage ?: "Klasör oluşturulamadı.")
            }
        }
    }

    fun renameDocument(doc: DriveDocument, newName: String) {
        renameManagedItem(buildManagedItemFromDocument(doc), newName)
    }

    fun deleteDocument(doc: DriveDocument) {
        deleteSingleItem(buildManagedItemFromDocument(doc))
    }

    private suspend fun readBytesForDocument(doc: DriveDocument): ByteArray {
        val targetId = doc.remotePathOrUrl ?: doc.id
        if (doc.sourceId == MediaSourceConfig.TEMP_PREVIEW_ID) {
            return withContext(Dispatchers.IO) { resolveTempPreviewFile(targetId).readBytes() }
        }
        val source = findAllExternalSources().firstOrNull { it.id == doc.sourceId }
        return when (source?.type) {
            MediaSourceType.LOCAL_DEVICE_STORAGE -> {
                runCatching { localClient.readBytes(targetId) }
                    .getOrElse { withContext(Dispatchers.IO) { resolveTempPreviewFile(targetId).readBytes() } }
            }
            MediaSourceType.WEBDAV, MediaSourceType.HTTP_SERVER -> webDavClient.downloadDocumentBytes(source, targetId)
            MediaSourceType.SMB_NAS -> smbNasClient.readDocumentBytes(source, targetId)
            MediaSourceType.INTERNAL_STORAGE, MediaSourceType.USB_STORAGE -> usbClient.readDocumentBytes(targetId)
            MediaSourceType.USB_DIRECT_DISK -> directUsbClient.readDocumentBytes(source.id, targetId)
            null, MediaSourceType.GOOGLE_DRIVE -> repository.downloadDocumentBytes(doc)
        }
    }

    private suspend fun writeBytesForDocument(doc: DriveDocument, bytes: ByteArray): DriveDocument {
        val source = findAllExternalSources().firstOrNull { it.id == doc.sourceId }
        val targetId = doc.remotePathOrUrl ?: doc.id
        return when (source?.type) {
            MediaSourceType.LOCAL_DEVICE_STORAGE -> {
                localClient.writeBytes(targetId, bytes)
                doc.copy(sizeBytes = bytes.size.toLong())
            }
            MediaSourceType.WEBDAV -> {
                webDavClient.uploadDocumentBytes(source, targetId, bytes, doc.mimeType)
                doc.copy(sizeBytes = bytes.size.toLong())
            }
            MediaSourceType.SMB_NAS -> {
                smbNasClient.writeDocumentBytes(source, targetId, bytes)
                doc.copy(sizeBytes = bytes.size.toLong())
            }
            MediaSourceType.INTERNAL_STORAGE, MediaSourceType.USB_STORAGE -> {
                usbClient.writeDocumentBytes(targetId, bytes)
                doc.copy(sizeBytes = bytes.size.toLong())
            }
            MediaSourceType.USB_DIRECT_DISK -> {
                val updatedEntry = directUsbClient.writeDocumentBytes(
                    sourceId = source.id,
                    parentDirId = doc.parentFolderId.orEmpty(),
                    entryId = targetId,
                    name = doc.name,
                    bytes = bytes
                )
                doc.copy(
                    id = updatedEntry.id,
                    remotePathOrUrl = updatedEntry.id,
                    sizeBytes = updatedEntry.sizeBytes
                )
            }
            null, MediaSourceType.GOOGLE_DRIVE -> {
                repository.uploadDocumentBytes(targetId, bytes, doc.mimeType)
                doc.copy(sizeBytes = bytes.size.toLong())
            }
            else -> throw IOException("Bu kaynak salt okunurdur. 'Farklı Kaydet' ile cihaza kaydedebilirsiniz.")
        }
    }

    // --- Full File Manager: Multi-Tab, Multi-Select, Clipboard, Transfer, ZIP, Properties ---

    fun refreshLocalStorageStats() {
        viewModelScope.launch(Dispatchers.IO) {
            val activePath = _browserState.value
                .takeIf { it.activeSourceType == MediaSourceType.LOCAL_DEVICE_STORAGE }
                ?.breadcrumbs?.lastOrNull()?.id
            _localStorageStats.value = localClient.getStorageStats(activePath)
            _mountedRemovableVolumes.value = localClient.listMountedRemovableVolumes()
        }
    }

    /**
     * Called when returning to the app (e.g., from Android's All Files Access settings screen).
     * Automatically upgrades the Internal Storage tab to the real device root (`/storage/emulated/0`)
     * and detects mounted USB flash drives without requiring a restart.
     */
    fun onStoragePermissionStateResumed() {
        viewModelScope.launch(Dispatchers.IO) {
            val hadFullAccess = _localStorageStats.value.hasAllFilesAccess
            val nowHasFullAccess = localClient.hasAllFilesAccess()
            val newRoot = localClient.rootPath
            val stats = localClient.getStorageStats()
            val removable = localClient.listMountedRemovableVolumes()
            withContext(Dispatchers.Main) {
                _localStorageStats.value = stats
                _mountedRemovableVolumes.value = removable
                if (!hadFullAccess && nowHasFullAccess) {
                    // Upgrade any LOCAL_DEVICE_STORAGE tab still pointing at app-scoped storage
                    _tabs.update { tabsList ->
                        tabsList.map { tab ->
                            if (tab.sourceId == MediaSourceConfig.LOCAL_DEVICE_ID) {
                                tab.copy(breadcrumbs = listOf(FolderBreadcrumb(newRoot, "Dahili Depolama")))
                            } else tab
                        }
                    }
                    if (_browserState.value.activeSourceId == MediaSourceConfig.LOCAL_DEVICE_ID) {
                        val crumbTitle = when (_browserState.value.activeTab) {
                            BrowserTab.ALL_VIDEOS -> "Videolar"
                            BrowserTab.ALL_IMAGES -> "Resimler"
                            else -> "Dahili Depolama"
                        }
                        _browserState.update {
                            it.copy(
                                breadcrumbs = listOf(FolderBreadcrumb(newRoot, crumbTitle)),
                                snackbarMessage = "Tüm dosyalara erişim etkinleştirildi — Dahili Depolama doğrudan açıldı"
                            )
                        }
                        loadCurrentView(reset = true)
                    }
                }
            }
        }
    }

    fun openLocalQuickFolder(subfolderName: String, displayLabel: String) {
        viewModelScope.launch {
            val targetDir = withContext(Dispatchers.IO) {
                localClient.resolveQuickSubfolder(subfolderName)
            }
            if (targetDir == null) {
                showMessage("'$displayLabel' klasörü bulunamadı. Tam dahili depolama için 'Tüm Dosyalara Erişim' izni verin.")
                return@launch
            }
            val rootPath = localClient.rootPath
            val crumbs = buildList {
                add(FolderBreadcrumb(rootPath, "Dahili Depolama"))
                if (targetDir.absolutePath != rootPath) {
                    add(FolderBreadcrumb(targetDir.absolutePath, displayLabel))
                }
            }
            clearSelection()
            _browserState.update {
                it.copy(
                    activeTab = BrowserTab.FOLDERS,
                    activeSourceId = MediaSourceConfig.LOCAL_DEVICE_ID,
                    activeSourceType = MediaSourceType.LOCAL_DEVICE_STORAGE,
                    activeSourceName = "Dahili Depolama",
                    isActiveSourceWritable = true,
                    breadcrumbs = crumbs,
                    isSearchActive = false,
                    searchQuery = "",
                    errorMessage = null
                )
            }
            syncActiveTabFromBrowserState()
            loadCurrentView(reset = true)
        }
    }

    val localRootPath: String
        get() = localClient.rootPath

    fun openMountedVolume(volume: MountedStorageVolume, inNewTab: Boolean = false) {
        val dir = File(volume.rootPath)
        if (!dir.exists() || !dir.isDirectory) {
            showMessage("USB / depolama birimi erişilebilir değil. 'Tüm Dosyalara Erişim' izni verin.")
            return
        }
        val crumbs = listOf(FolderBreadcrumb(dir.absolutePath, volume.name))
        if (inNewTab) {
            syncActiveTabFromBrowserState()
            val newTab = FileManagerTab(
                id = "tab_${UUID.randomUUID().toString().take(8)}",
                sourceId = MediaSourceConfig.LOCAL_DEVICE_ID,
                sourceType = MediaSourceType.LOCAL_DEVICE_STORAGE,
                sourceName = volume.name,
                breadcrumbs = crumbs,
                fileFilterMode = FileFilterMode.ALL
            )
            _tabs.update { it + newTab }
            _activeTabId.value = newTab.id
        }
        clearSelection()
        _browserState.update {
            it.copy(
                activeTab = BrowserTab.FOLDERS,
                activeSourceId = MediaSourceConfig.LOCAL_DEVICE_ID,
                activeSourceType = MediaSourceType.LOCAL_DEVICE_STORAGE,
                activeSourceName = volume.name,
                isActiveSourceWritable = true,
                breadcrumbs = crumbs,
                isSearchActive = false,
                searchQuery = "",
                errorMessage = null
            )
        }
        syncActiveTabFromBrowserState()
        loadCurrentView(reset = true)
    }

    fun buildSafSubfolderIntent(subfolder: String): Intent {
        return UsbStorageClient.buildGrantInternalSubfolderIntent(appContext, subfolder)
    }

    private fun syncActiveTabFromBrowserState() {
        val state = _browserState.value
        if (state.activeTab != BrowserTab.FOLDERS) return
        val tabId = _activeTabId.value
        _tabs.update { currentTabs ->
            currentTabs.map { tab ->
                if (tab.id == tabId) {
                    tab.copy(
                        sourceId = state.activeSourceId,
                        sourceType = state.activeSourceType,
                        sourceName = state.activeSourceName,
                        breadcrumbs = state.breadcrumbs,
                        fileFilterMode = state.fileFilterMode
                    )
                } else {
                    tab
                }
            }
        }
    }

    fun switchTab(tabId: String) {
        val target = _tabs.value.firstOrNull { it.id == tabId } ?: return
        clearSelection()
        _activeTabId.value = tabId
        _browserState.update {
            it.copy(
                activeTab = BrowserTab.FOLDERS,
                activeSourceId = target.sourceId,
                activeSourceType = target.sourceType,
                activeSourceName = target.sourceName,
                isActiveSourceWritable = isSourceWritable(target.sourceId, target.sourceType),
                breadcrumbs = target.breadcrumbs,
                fileFilterMode = target.fileFilterMode,
                isSearchActive = false,
                searchQuery = "",
                errorMessage = null
            )
        }
        loadCurrentView(reset = true)
    }

    fun openNewTab(sourceId: String) {
        val effectiveId = if (sourceId == MediaSourceConfig.GOOGLE_DRIVE_ID) {
            MediaSourceConfig.LOCAL_DEVICE_ID
        } else {
            sourceId
        }
        val source = findAllExternalSources().firstOrNull { it.id == effectiveId } ?: return
        val newTab = FileManagerTab(
            id = "tab_${UUID.randomUUID().toString().take(8)}",
            sourceId = source.id,
            sourceType = source.type,
            sourceName = source.name,
            breadcrumbs = listOf(FolderBreadcrumb(resolveRootFolderId(source), source.name))
        )
        _tabs.update { it + newTab }
        switchTab(newTab.id)
    }

    fun duplicateCurrentTab() {
        syncActiveTabFromBrowserState()
        val current = _tabs.value.firstOrNull { it.id == _activeTabId.value } ?: return
        val copy = current.copy(id = "tab_${UUID.randomUUID().toString().take(8)}")
        _tabs.update { it + copy }
        switchTab(copy.id)
    }

    fun openFolderInNewTab(folder: DriveFolder) {
        val state = _browserState.value
        val newTab = FileManagerTab(
            id = "tab_${UUID.randomUUID().toString().take(8)}",
            sourceId = state.activeSourceId,
            sourceType = state.activeSourceType,
            sourceName = state.activeSourceName,
            breadcrumbs = state.breadcrumbs + FolderBreadcrumb(folder.id, folder.name),
            fileFilterMode = state.fileFilterMode
        )
        _tabs.update { it + newTab }
        switchTab(newTab.id)
    }

    fun closeTab(tabId: String) {
        val currentList = _tabs.value
        if (currentList.size <= 1) return
        val idx = currentList.indexOfFirst { it.id == tabId }
        if (idx < 0) return
        val updated = currentList.filterNot { it.id == tabId }
        _tabs.value = updated
        if (_activeTabId.value == tabId) {
            val nextIdx = (idx - 1).coerceAtLeast(0).coerceAtMost(updated.lastIndex)
            switchTab(updated[nextIdx].id)
        }
    }

    fun toggleSelectionMode() {
        if (_isSelectionMode.value) {
            clearSelection()
        } else {
            _isSelectionMode.value = true
        }
    }

    fun toggleItemSelection(key: String) {
        _selectedItemKeys.update { current ->
            val next = if (key in current) current - key else current + key
            _isSelectionMode.value = next.isNotEmpty()
            next
        }
    }

    fun clearSelection() {
        _selectedItemKeys.value = emptySet()
        _isSelectionMode.value = false
    }

    fun selectAllVisible() {
        val allKeys = collectAllVisibleManagedItems().map { it.key }.toSet()
        _selectedItemKeys.value = allKeys
        _isSelectionMode.value = allKeys.isNotEmpty()
    }

    fun invertSelection() {
        val allKeys = collectAllVisibleManagedItems().map { it.key }.toSet()
        val inverted = allKeys - _selectedItemKeys.value
        _selectedItemKeys.value = inverted
        _isSelectionMode.value = inverted.isNotEmpty()
    }

    fun buildManagedItemFromFolder(folder: DriveFolder): FileManagerItem {
        val state = _browserState.value
        val readOnly = !isSourceWritable(state.activeSourceId, state.activeSourceType)
        return FileManagerItem(
            key = folderSelectionKey(folder.id),
            kind = ManagedItemKind.FOLDER,
            name = folder.name,
            sourceId = state.activeSourceId,
            sourceType = state.activeSourceType,
            nativeId = folder.id,
            parentFolderId = state.breadcrumbs.lastOrNull()?.id,
            mimeType = "vnd.android.document/directory",
            sizeBytes = 0L,
            modifiedTime = folder.modifiedTime,
            isReadOnly = readOnly,
            isEncryptedVault = folder.isEncryptedVault
        )
    }

    fun buildManagedItemFromVideo(video: DriveVideo): FileManagerItem {
        val state = _browserState.value
        val resolvedSourceId = video.sourceId ?: state.activeSourceId
        val readOnly = !isSourceWritable(resolvedSourceId, state.activeSourceType)
        return FileManagerItem(
            key = videoSelectionKey(video.id),
            kind = ManagedItemKind.VIDEO,
            name = video.name,
            sourceId = resolvedSourceId,
            sourceType = state.activeSourceType,
            nativeId = video.nativeId ?: video.customStreamUrl ?: video.id,
            parentFolderId = video.parentFolderId ?: state.breadcrumbs.lastOrNull()?.id,
            mimeType = video.mimeType,
            sizeBytes = video.sizeBytes,
            modifiedTime = video.modifiedTime,
            isReadOnly = readOnly,
            customMediaUrl = video.customStreamUrl
        )
    }

    fun buildManagedItemFromImage(image: DriveImage): FileManagerItem {
        val state = _browserState.value
        val resolvedSourceId = image.sourceId ?: state.activeSourceId
        val readOnly = !isSourceWritable(resolvedSourceId, state.activeSourceType)
        return FileManagerItem(
            key = imageSelectionKey(image.id),
            kind = ManagedItemKind.IMAGE,
            name = image.name,
            sourceId = resolvedSourceId,
            sourceType = state.activeSourceType,
            nativeId = image.nativeId ?: image.customMediaUrl ?: image.id,
            parentFolderId = image.parentFolderId ?: state.breadcrumbs.lastOrNull()?.id,
            mimeType = image.mimeType,
            sizeBytes = image.sizeBytes,
            modifiedTime = image.modifiedTime,
            isReadOnly = readOnly,
            customMediaUrl = image.customMediaUrl
        )
    }

    fun buildManagedItemFromDocument(doc: DriveDocument): FileManagerItem {
        val state = _browserState.value
        val resolvedSourceType = findAllExternalSources()
            .firstOrNull { it.id == doc.sourceId }?.type
            ?: state.activeSourceType
        return FileManagerItem(
            key = documentSelectionKey(doc.id),
            kind = ManagedItemKind.DOCUMENT,
            name = doc.name,
            sourceId = doc.sourceId ?: state.activeSourceId,
            sourceType = resolvedSourceType,
            nativeId = doc.remotePathOrUrl ?: doc.id,
            parentFolderId = doc.parentFolderId ?: state.breadcrumbs.lastOrNull()?.id,
            mimeType = doc.mimeType,
            sizeBytes = doc.sizeBytes,
            modifiedTime = doc.modifiedTime,
            isReadOnly = doc.isReadOnlySource,
            document = doc
        )
    }

    private fun collectAllVisibleManagedItems(): List<FileManagerItem> {
        val state = _browserState.value
        val filter = state.fileFilterMode
        val items = mutableListOf<FileManagerItem>()
        items.addAll(state.folders.map { buildManagedItemFromFolder(it) })
        if (filter == FileFilterMode.ALL || filter == FileFilterMode.VIDEOS) {
            items.addAll(state.videos.map { buildManagedItemFromVideo(it) })
        }
        if (filter == FileFilterMode.ALL || filter == FileFilterMode.IMAGES) {
            items.addAll(state.images.map { buildManagedItemFromImage(it) })
        }
        if (filter == FileFilterMode.ALL || filter == FileFilterMode.DOCUMENTS) {
            items.addAll(state.documents.map { buildManagedItemFromDocument(it) })
        }
        return items
    }

    fun getSelectedManagedItems(): List<FileManagerItem> {
        val keys = _selectedItemKeys.value
        if (keys.isEmpty()) return emptyList()
        return collectAllVisibleManagedItems().filter { it.key in keys }
    }

    fun copySelectedItems() {
        val selected = getSelectedManagedItems()
        if (selected.isEmpty()) return
        _clipboard.value = FileClipboardState(items = selected, mode = ClipboardMode.COPY)
        clearSelection()
        showMessage("${selected.size} öğe kopyalandı. Hedef klasörde 'Yapıştır'a dokunun.")
    }

    fun cutSelectedItems() {
        val selected = getSelectedManagedItems()
        if (selected.isEmpty()) return
        if (selected.any { it.isReadOnly }) {
            showMessage("Salt okunur kaynaktaki öğeler kesilemez; yalnızca kopyalanabilir.")
            return
        }
        _clipboard.value = FileClipboardState(items = selected, mode = ClipboardMode.CUT)
        clearSelection()
        showMessage("${selected.size} öğe kesildi. Hedef klasörde 'Yapıştır'a dokunun.")
    }

    fun copySingleItem(item: FileManagerItem) {
        _clipboard.value = FileClipboardState(items = listOf(item), mode = ClipboardMode.COPY)
        showMessage("'${item.name}' kopyalandı")
    }

    fun cutSingleItem(item: FileManagerItem) {
        if (item.isReadOnly) {
            showMessage("Salt okunur kaynaktaki öğeler kesilemez; kopyalamayı deneyin.")
            return
        }
        _clipboard.value = FileClipboardState(items = listOf(item), mode = ClipboardMode.CUT)
        showMessage("'${item.name}' kesildi")
    }

    fun clearClipboard() {
        _clipboard.value = null
    }

    fun cancelTransfer() {
        transferJob?.cancel()
        _transferProgress.value = FileTransferProgress()
        showMessage("Dosya işlemi iptal edildi")
    }

    fun pasteClipboardHere() {
        val clip = _clipboard.value ?: return
        val state = _browserState.value
        if (!state.canCreateInCurrentFolder) {
            showMessage("Bu konuma yapıştırılamaz. Yazılabilir bir klasör açın.")
            return
        }
        val destFolderId = state.breadcrumbs.lastOrNull()?.id.orEmpty()
        val destSourceId = state.activeSourceId
        val destSourceType = state.activeSourceType

        transferJob?.cancel()
        transferJob = viewModelScope.launch {
            val opLabel = if (clip.mode == ClipboardMode.CUT) "Taşınıyor" else "Kopyalanıyor"
            _transferProgress.value = FileTransferProgress(
                isRunning = true,
                operationLabel = opLabel,
                completedCount = 0,
                totalCount = clip.items.size,
                currentItemName = clip.items.firstOrNull()?.name.orEmpty()
            )
            try {
                val count = fileTransferEngine.pasteItems(
                    clipboard = clip,
                    destSourceId = destSourceId,
                    destSourceType = destSourceType,
                    destFolderId = destFolderId
                ) { done, total, current ->
                    _transferProgress.value = FileTransferProgress(
                        isRunning = true,
                        operationLabel = opLabel,
                        completedCount = done,
                        totalCount = total,
                        currentItemName = current
                    )
                }
                if (clip.mode == ClipboardMode.CUT) {
                    _clipboard.value = null
                }
                _transferProgress.value = FileTransferProgress()
                showMessage(
                    if (clip.mode == ClipboardMode.CUT) "$count öğe taşındı" else "$count öğe yapıştırıldı"
                )
                refresh()
            } catch (_: CancellationException) {
                _transferProgress.value = FileTransferProgress()
            } catch (e: Exception) {
                _transferProgress.value = FileTransferProgress()
                showMessage(e.localizedMessage ?: "Yapıştırma işlemi başarısız.")
            }
        }
    }

    fun renameManagedItem(item: FileManagerItem, newName: String) {
        viewModelScope.launch {
            try {
                fileTransferEngine.renameItem(item, newName)
                clearSelection()
                showMessage("Yeniden adlandırıldı: $newName")
                refresh()
            } catch (e: Exception) {
                showMessage(e.localizedMessage ?: "Yeniden adlandırılamadı.")
            }
        }
    }

    fun deleteSelectedItems() {
        val items = getSelectedManagedItems()
        if (items.isEmpty()) return
        deleteManagedItemsList(items)
    }

    fun deleteSingleItem(item: FileManagerItem) {
        deleteManagedItemsList(listOf(item))
    }

    private fun deleteManagedItemsList(items: List<FileManagerItem>) {
        transferJob?.cancel()
        transferJob = viewModelScope.launch {
            _transferProgress.value = FileTransferProgress(
                isRunning = true,
                operationLabel = "Siliniyor",
                completedCount = 0,
                totalCount = items.size,
                currentItemName = items.firstOrNull()?.name.orEmpty()
            )
            try {
                fileTransferEngine.deleteItems(items) { done, total, current ->
                    _transferProgress.value = FileTransferProgress(
                        isRunning = true,
                        operationLabel = "Siliniyor",
                        completedCount = done,
                        totalCount = total,
                        currentItemName = current
                    )
                }
                clearSelection()
                _transferProgress.value = FileTransferProgress()
                showMessage(
                    if (items.size == 1) "${items.first().name} silindi" else "${items.size} öğe silindi"
                )
                refresh()
            } catch (_: CancellationException) {
                _transferProgress.value = FileTransferProgress()
            } catch (e: Exception) {
                _transferProgress.value = FileTransferProgress()
                showMessage(e.localizedMessage ?: "Silme işlemi başarısız.")
            }
        }
    }

    fun duplicateManagedItem(item: FileManagerItem) {
        viewModelScope.launch {
            try {
                fileTransferEngine.duplicateItem(item)
                clearSelection()
                showMessage("'${item.name}' çoğaltıldı")
                refresh()
            } catch (e: Exception) {
                showMessage(e.localizedMessage ?: "Çoğaltma başarısız.")
            }
        }
    }

    fun compressSelectedToZip(zipName: String) {
        val items = getSelectedManagedItems()
        if (items.isEmpty()) return
        val state = _browserState.value
        val destFolderId = state.breadcrumbs.lastOrNull()?.id.orEmpty()
        transferJob?.cancel()
        transferJob = viewModelScope.launch {
            _transferProgress.value = FileTransferProgress(
                isRunning = true,
                operationLabel = "ZIP oluşturuluyor",
                completedCount = 0,
                totalCount = items.size,
                currentItemName = zipName
            )
            try {
                fileTransferEngine.compressToZip(
                    items = items,
                    destSourceId = state.activeSourceId,
                    destSourceType = state.activeSourceType,
                    destFolderId = destFolderId,
                    zipName = zipName
                ) { done, total, current ->
                    _transferProgress.value = FileTransferProgress(
                        isRunning = true,
                        operationLabel = "ZIP oluşturuluyor",
                        completedCount = done,
                        totalCount = total,
                        currentItemName = current
                    )
                }
                clearSelection()
                _transferProgress.value = FileTransferProgress()
                showMessage("ZIP arşivi oluşturuldu: $zipName")
                refresh()
            } catch (_: CancellationException) {
                _transferProgress.value = FileTransferProgress()
            } catch (e: Exception) {
                _transferProgress.value = FileTransferProgress()
                showMessage(e.localizedMessage ?: "ZIP sıkıştırma başarısız.")
            }
        }
    }

    fun extractZipItem(item: FileManagerItem) {
        val state = _browserState.value
        val destFolderId = state.breadcrumbs.lastOrNull()?.id.orEmpty()
        val isLocal = item.sourceType == MediaSourceType.LOCAL_DEVICE_STORAGE &&
            state.activeSourceType == MediaSourceType.LOCAL_DEVICE_STORAGE
        transferJob?.cancel()
        transferJob = viewModelScope.launch {
            _transferProgress.value = FileTransferProgress(
                isRunning = true,
                operationLabel = "Arşiv çıkarılıyor",
                completedCount = 0,
                totalCount = 1,
                currentItemName = item.name
            )
            try {
                if (isLocal) {
                    val srcFile = File(item.nativeId)
                    val destDir = File(destFolderId).takeIf { it.isDirectory }
                        ?: srcFile.parentFile
                        ?: localClient.rootDir
                    val outDir = archiveEngine.extractArchive(
                        archiveFile = srcFile,
                        destDir = destDir,
                        displayName = item.name,
                        selectedPaths = null,
                        password = null,
                        createSubfolder = true
                    )
                    clearSelection()
                    _transferProgress.value = FileTransferProgress()
                    showMessage("Arşiv çıkarıldı: ${outDir.name}")
                    refresh()
                } else {
                    val count = fileTransferEngine.extractZip(
                        item = item,
                        destSourceId = state.activeSourceId,
                        destSourceType = state.activeSourceType,
                        destFolderId = destFolderId
                    ) { done, total, current ->
                        _transferProgress.value = FileTransferProgress(
                            isRunning = true,
                            operationLabel = "Arşiv çıkarılıyor",
                            completedCount = done,
                            totalCount = total,
                            currentItemName = current
                        )
                    }
                    clearSelection()
                    _transferProgress.value = FileTransferProgress()
                    showMessage("Arşiv çıkarıldı ($count dosya)")
                    refresh()
                }
            } catch (_: CancellationException) {
                _transferProgress.value = FileTransferProgress()
            } catch (_: ArchivePasswordRequiredException) {
                _transferProgress.value = FileTransferProgress()
                openArchiveItem(item)
            } catch (e: Exception) {
                _transferProgress.value = FileTransferProgress()
                showMessage(e.localizedMessage ?: "Arşiv çıkarılamadı.")
            }
        }
    }

    fun importFilesToCurrentFolder(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val state = _browserState.value
        if (!state.canCreateInCurrentFolder) {
            showMessage("Bu konuma dosya aktarılamaz.")
            return
        }
        val destFolderId = state.breadcrumbs.lastOrNull()?.id.orEmpty()
        val source = findActiveExternalSource()
        transferJob?.cancel()
        transferJob = viewModelScope.launch {
            _transferProgress.value = FileTransferProgress(
                isRunning = true,
                operationLabel = "İçe aktarılıyor",
                completedCount = 0,
                totalCount = uris.size,
                currentItemName = ""
            )
            try {
                val importedCount = withContext(Dispatchers.IO) {
                    when (state.activeSourceType) {
                        MediaSourceType.LOCAL_DEVICE_STORAGE -> {
                            localClient.importUrisToDirectory(uris, destFolderId.ifBlank { localClient.rootPath })
                        }
                        MediaSourceType.INTERNAL_STORAGE, MediaSourceType.USB_STORAGE -> {
                            val src = source ?: throw IOException("Kaynak bulunamadı.")
                            usbClient.importUrisToFolder(src, destFolderId, uris)
                        }
                        else -> {
                            var count = 0
                            uris.forEachIndexed { idx, uri ->
                                val doc = androidx.documentfile.provider.DocumentFile.fromSingleUri(appContext, uri)
                                val name = doc?.name?.takeIf { it.isNotBlank() }
                                    ?: uri.lastPathSegment?.substringAfterLast('/')
                                    ?: "dosya_${System.currentTimeMillis()}"
                                val mime = doc?.type ?: appContext.contentResolver.getType(uri)
                                    ?: MediaFileClassifier.guessMimeType(name, "application/octet-stream")
                                _transferProgress.value = FileTransferProgress(
                                    isRunning = true,
                                    operationLabel = "İçe aktarılıyor",
                                    completedCount = idx,
                                    totalCount = uris.size,
                                    currentItemName = name
                                )
                                val bytes = appContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                                    ?: return@forEachIndexed
                                when (state.activeSourceType) {
                                    MediaSourceType.GOOGLE_DRIVE -> repository.createDocument(destFolderId, name, bytes, mime)
                                    MediaSourceType.WEBDAV -> webDavClient.createDocument(source!!, destFolderId, name, bytes, mime)
                                    MediaSourceType.SMB_NAS -> smbNasClient.createDocument(source!!, destFolderId, name, bytes, mime)
                                    MediaSourceType.USB_DIRECT_DISK -> directUsbClient.createDocument(source!!, destFolderId, name, bytes, mime)
                                    else -> throw IOException("Kaynak salt okunur.")
                                }
                                count++
                            }
                            count
                        }
                    }
                }
                _transferProgress.value = FileTransferProgress()
                showMessage("$importedCount dosya içe aktarıldı")
                refresh()
            } catch (e: Exception) {
                _transferProgress.value = FileTransferProgress()
                showMessage(e.localizedMessage ?: "Dosyalar içe aktarılamadı.")
            }
        }
    }

    fun openPropertiesForItem(item: FileManagerItem) {
        val location = _browserState.value.breadcrumbs.joinToString(" / ") { it.name }
        viewModelScope.launch {
            _itemProperties.value = ItemPropertiesInfo(
                item = item,
                locationLabel = location,
                pathOrId = item.nativeId,
                resolvedSizeBytes = item.sizeBytes
            )
            val detailed = runCatching {
                fileTransferEngine.loadProperties(item, location)
            }.getOrNull()
            if (detailed != null && _itemProperties.value?.item?.key == item.key) {
                _itemProperties.value = detailed
            }
        }
    }

    fun dismissProperties() {
        _itemProperties.value = null
    }

    suspend fun prepareShareUrisForSelected(): Result<List<Uri>> {
        val items = getSelectedManagedItems().filterNot { it.isDirectory }
        if (items.isEmpty()) {
            return Result.failure(IOException("Paylaşmak için en az bir dosya seçin (klasörler paylaşılamaz)."))
        }
        return withContext(Dispatchers.IO) {
            runCatching {
                val uris = mutableListOf<Uri>()
                val shareDir = File(appContext.cacheDir, "doc_cache").apply { mkdirs() }
                items.forEach { item ->
                    when (item.sourceType) {
                        MediaSourceType.LOCAL_DEVICE_STORAGE -> {
                            uris.add(localClient.getContentUriForFile(File(item.nativeId)))
                        }
                        MediaSourceType.INTERNAL_STORAGE, MediaSourceType.USB_STORAGE -> {
                            uris.add(Uri.parse(item.nativeId))
                        }
                        else -> {
                            val bytes = fileTransferEngine.readItemBytes(item)
                            val safeName = item.name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                            val tmp = File(shareDir, "${MediaFileClassifier.safeStableId("sh", item.nativeId).take(10)}_$safeName")
                            tmp.writeBytes(bytes)
                            uris.add(
                                FileProvider.getUriForFile(
                                    appContext,
                                    "${BuildConfig.APPLICATION_ID}.fileprovider",
                                    tmp
                                )
                            )
                        }
                    }
                }
                uris
            }
        }
    }

    companion object {
        private const val VAULT_ENTRY_PREFIX = "vault_entry::"
        fun folderSelectionKey(id: String): String = "folder:$id"
        fun videoSelectionKey(id: String): String = "video:$id"
        fun imageSelectionKey(id: String): String = "image:$id"
        fun documentSelectionKey(id: String): String = "doc:$id"
    }

    private suspend fun writeDocumentToCacheFile(doc: DriveDocument, bytes: ByteArray): File =
        withContext(Dispatchers.IO) {
            val dir = File(appContext.cacheDir, "doc_cache").apply { mkdirs() }
            val exportExt = MediaFileClassifier.googleExportMimeFor(doc.mimeType)?.second
            val baseSafe = doc.name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val finalName = if (exportExt != null && !baseSafe.lowercase().endsWith(".$exportExt")) {
                "$baseSafe.$exportExt"
            } else {
                baseSafe
            }
            val file = File(dir, "${MediaFileClassifier.safeStableId("f", doc.id).take(12)}_$finalName")
            file.writeBytes(bytes)
            file
        }

    fun savePlaybackProgress(videoId: String, positionMs: Long, durationMs: Long) {
        viewModelScope.launch {
            prefsStore.savePlaybackPosition(videoId, positionMs, durationMs)
        }
    }

    fun clearThumbnailCache() {
        viewModelScope.launch {
            stopGenerateAllThumbnails()
            cancelAllThumbnailJobs()
            thumbnailEngine.clearCache()
            _thumbnailStates.value = emptyMap()
            _folderCoverStates.value = emptyMap()
            refreshCacheSize()
            _browserState.update {
                it.copy(snackbarMessage = "Küçük resim önbelleği temizlendi")
            }
        }
    }

    fun consumeSnackbar() {
        _browserState.update { it.copy(snackbarMessage = null) }
    }

    private fun refreshCacheSize() {
        viewModelScope.launch {
            val bytes = thumbnailEngine.getCacheSizeBytes()
            _browserState.update { it.copy(thumbCacheSizeBytes = bytes) }
        }
    }

    private fun cancelAllThumbnailJobs() {
        activeThumbnailJobs.values.forEach { it.cancel() }
        activeThumbnailJobs.clear()
        activeFolderCoverJobs.values.forEach { it.cancel() }
        activeFolderCoverJobs.clear()
    }

    // ============================================================================================
    // BOOKMARKS / FAVORITE FOLDERS
    // ============================================================================================

    fun isCurrentFolderBookmarked(): Boolean {
        val state = _browserState.value
        val currentId = state.breadcrumbs.lastOrNull()?.id.orEmpty()
        return favoriteBookmarks.value.any {
            it.sourceId == state.activeSourceId && it.folderId == currentId
        }
    }

    fun toggleBookmarkForCurrentFolder() {
        val state = _browserState.value
        if (state.activeTab != BrowserTab.FOLDERS) return
        val crumb = state.breadcrumbs.lastOrNull() ?: return
        viewModelScope.launch {
            val current = favoriteBookmarks.value
            val existing = current.firstOrNull {
                it.sourceId == state.activeSourceId && it.folderId == crumb.id
            }
            if (existing != null) {
                prefsStore.saveFavoriteBookmarks(current.filterNot { it.id == existing.id })
                showMessage("'${crumb.name}' favorilerden kaldırıldı")
            } else {
                val bookmark = FavoriteFolderBookmark(
                    id = "bm_${UUID.randomUUID().toString().replace("-", "").take(10)}",
                    name = crumb.name,
                    sourceId = state.activeSourceId,
                    sourceType = state.activeSourceType,
                    folderId = crumb.id,
                    sourceName = state.activeSourceName
                )
                prefsStore.saveFavoriteBookmarks(current + bookmark)
                showMessage("'${crumb.name}' favorilere eklendi")
            }
        }
    }

    fun removeBookmark(bookmarkId: String) {
        viewModelScope.launch {
            prefsStore.saveFavoriteBookmarks(favoriteBookmarks.value.filterNot { it.id == bookmarkId })
        }
    }

    fun openBookmark(bookmark: FavoriteFolderBookmark) {
        val source = findAllExternalSources().firstOrNull { it.id == bookmark.sourceId }
        if (source == null) {
            showMessage("Bu favorinin bağlı olduğu kaynak şu anda mevcut değil.")
            return
        }
        val rootId = resolveRootFolderId(source)
        val rootName = source.name
        val crumbs = if (bookmark.folderId == rootId) {
            listOf(FolderBreadcrumb(rootId, rootName))
        } else {
            listOf(
                FolderBreadcrumb(rootId, rootName),
                FolderBreadcrumb(bookmark.folderId, bookmark.name)
            )
        }
        clearSelection()
        _browserState.update {
            it.copy(
                activeTab = BrowserTab.FOLDERS,
                activeSourceId = bookmark.sourceId,
                activeSourceType = bookmark.sourceType,
                activeSourceName = bookmark.sourceName.ifBlank { rootName },
                isActiveSourceWritable = isSourceWritable(bookmark.sourceId, bookmark.sourceType),
                breadcrumbs = crumbs,
                isSearchActive = false,
                searchQuery = "",
                errorMessage = null
            )
        }
        syncActiveTabFromBrowserState()
        loadCurrentView(reset = true)
    }

    // ============================================================================================
    // ENCRYPTED FOLDERS (VAULTS) ON INTERNAL STORAGE & USB DRIVES
    // ============================================================================================

    fun canCreateEncryptedFolderHere(): Boolean {
        val state = _browserState.value
        if (!state.canCreateInCurrentFolder) return false
        return state.activeSourceType == MediaSourceType.LOCAL_DEVICE_STORAGE ||
            state.activeSourceType == MediaSourceType.USB_STORAGE ||
            state.activeSourceType == MediaSourceType.INTERNAL_STORAGE
    }

    fun getVaultStorageTargets(): List<VaultStorageTarget> {
        val targets = mutableListOf<VaultStorageTarget>()
        val state = _browserState.value
        val currentParentId = state.breadcrumbs.lastOrNull()?.id.orEmpty()
        val currentTitle = state.breadcrumbs.lastOrNull()?.name.orEmpty()

        // 1. Current browsed folder (if writable Local / mounted USB / SAF USB)
        if (canCreateEncryptedFolderHere() && currentParentId.isNotBlank()) {
            val isUsbCurrent = state.activeSourceType == MediaSourceType.USB_STORAGE ||
                (state.activeSourceType == MediaSourceType.LOCAL_DEVICE_STORAGE &&
                    _mountedRemovableVolumes.value.any { currentParentId.startsWith(it.rootPath) })
            targets.add(
                VaultStorageTarget(
                    id = "current_folder",
                    label = "Mevcut Klasör ($currentTitle)",
                    subtitle = if (state.activeSourceType == MediaSourceType.LOCAL_DEVICE_STORAGE) {
                        currentParentId
                    } else {
                        state.activeSourceName
                    },
                    sourceId = state.activeSourceId,
                    sourceType = state.activeSourceType,
                    parentPathOrUri = currentParentId,
                    isUsb = isUsbCurrent
                )
            )
        }

        // 2. Primary Internal Storage root
        if (targets.none { it.parentPathOrUri == localClient.rootPath }) {
            targets.add(
                VaultStorageTarget(
                    id = "internal_root",
                    label = "Dahili Depolama",
                    subtitle = localClient.rootPath,
                    sourceId = MediaSourceConfig.LOCAL_DEVICE_ID,
                    sourceType = MediaSourceType.LOCAL_DEVICE_STORAGE,
                    parentPathOrUri = localClient.rootPath,
                    isUsb = false
                )
            )
        }

        // 3. Mounted removable USB drives / SD cards (/storage/<UUID>)
        _mountedRemovableVolumes.value.forEach { vol ->
            if (targets.none { it.parentPathOrUri == vol.rootPath }) {
                targets.add(
                    VaultStorageTarget(
                        id = "usb_vol_${vol.id}",
                        label = vol.name,
                        subtitle = vol.rootPath,
                        sourceId = vol.id,
                        sourceType = MediaSourceType.LOCAL_DEVICE_STORAGE,
                        parentPathOrUri = vol.rootPath,
                        isUsb = true
                    )
                )
            }
        }

        // 4. Connected SAF USB / folder sources
        savedSources.value
            .filter { it.type == MediaSourceType.USB_STORAGE || it.type == MediaSourceType.INTERNAL_STORAGE }
            .forEach { src ->
                if (targets.none { it.parentPathOrUri == src.treeUri }) {
                    targets.add(
                        VaultStorageTarget(
                            id = "saf_${src.id}",
                            label = src.name,
                            subtitle = "USB / SAF Depolama",
                            sourceId = src.id,
                            sourceType = src.type,
                            parentPathOrUri = src.treeUri,
                            isUsb = true
                        )
                    )
                }
            }

        return targets
    }

    fun refreshDiscoveredVaults() {
        viewModelScope.launch {
            _discoveredVaults.value = discoverAllAvailableVaults()
        }
    }

    fun openDiscoveredVault(location: VaultLocation) {
        openVaultLocation(location)
    }

    fun setVaultGalleryView(isGallery: Boolean) {
        viewModelScope.launch { prefsStore.setVaultGalleryView(isGallery) }
    }

    fun setVaultGridColumns(columns: Int) {
        viewModelScope.launch { prefsStore.setVaultGridColumns(columns) }
    }

    private suspend fun createVaultAtTarget(
        folderName: String,
        password: String,
        target: VaultStorageTarget?
    ): VaultLocation {
        if (target != null) {
            return when (target.sourceType) {
                MediaSourceType.LOCAL_DEVICE_STORAGE -> {
                    val parentDir = localClient.resolveSafeDir(target.parentPathOrUri.ifBlank { localClient.rootPath })
                    val cleanLabel = target.label.removePrefix("Mevcut Klasör (").removeSuffix(")")
                    vaultEngine.createLocalVault(
                        parentDir = parentDir,
                        vaultName = folderName,
                        password = password,
                        sourceId = target.sourceId,
                        storageLabel = cleanLabel.ifBlank { "Dahili Depolama" }
                    )
                }
                MediaSourceType.USB_STORAGE, MediaSourceType.INTERNAL_STORAGE -> {
                    val src = findAllExternalSources().firstOrNull { it.id == target.sourceId }
                        ?: throw IOException("USB kaynağı bulunamadı.")
                    vaultEngine.createSafVault(src, target.parentPathOrUri, folderName, password)
                }
                else -> {
                    vaultEngine.createLocalVault(
                        parentDir = localClient.rootDir,
                        vaultName = folderName,
                        password = password,
                        sourceId = MediaSourceConfig.LOCAL_DEVICE_ID,
                        storageLabel = "Dahili Depolama"
                    )
                }
            }
        }

        val state = _browserState.value
        val parentId = state.breadcrumbs.lastOrNull()?.id.orEmpty()
        return when (state.activeSourceType) {
            MediaSourceType.LOCAL_DEVICE_STORAGE -> {
                val parentDir = localClient.resolveSafeDir(parentId.ifBlank { localClient.rootPath })
                vaultEngine.createLocalVault(
                    parentDir = parentDir,
                    vaultName = folderName,
                    password = password,
                    sourceId = state.activeSourceId,
                    storageLabel = state.activeSourceName
                )
            }
            MediaSourceType.USB_STORAGE, MediaSourceType.INTERNAL_STORAGE -> {
                val src = findActiveExternalSource() ?: throw IOException("USB kaynağı bulunamadı.")
                vaultEngine.createSafVault(src, parentId, folderName, password)
            }
            else -> {
                vaultEngine.createLocalVault(
                    parentDir = localClient.rootDir,
                    vaultName = folderName,
                    password = password,
                    sourceId = MediaSourceConfig.LOCAL_DEVICE_ID,
                    storageLabel = "Dahili Depolama"
                )
            }
        }
    }

    fun createEncryptedFolder(
        folderName: String,
        password: String,
        rememberPassword: Boolean = true,
        target: VaultStorageTarget? = null
    ) {
        if (target == null && !canCreateEncryptedFolderHere()) {
            showMessage("Şifreli klasör yalnızca Dahili Depolama veya USB bellekte oluşturulabilir.")
            return
        }
        viewModelScope.launch {
            try {
                val location = createVaultAtTarget(folderName, password, target)
                if (rememberPassword) {
                    val vaultKey = EncryptedDiskPasswordStore.buildVaultKey(location.folderPathOrUri)
                    diskPasswordStore.saveVaultPassword(vaultKey, password)
                }
                showMessage("Şifreli klasör oluşturuldu: ${location.name}")
                refreshDiscoveredVaults()
                refresh()
                openVaultLocation(location)
            } catch (e: Exception) {
                showMessage(e.localizedMessage ?: "Şifreli klasör oluşturulamadı.")
            }
        }
    }

    private fun openVaultLocation(
        location: VaultLocation,
        pendingItemsToEncrypt: List<FileManagerItem> = emptyList(),
        pendingDeleteOriginals: Boolean = false,
        pendingTargetSubpath: String = ""
    ) {
        viewModelScope.launch {
            val alreadyOpen = runCatching { vaultEngine.openAlreadyUnlockedVaultSnapshot(location) }.getOrNull()
            if (alreadyOpen != null) {
                _vaultSession.value = UnlockedVaultSession(
                    location = location,
                    manifest = alreadyOpen.manifest,
                    entries = alreadyOpen.entries,
                    folders = alreadyOpen.folders,
                    currentSubpath = pendingTargetSubpath
                )
                if (pendingItemsToEncrypt.isNotEmpty()) {
                    encryptAndMoveItemsIntoVault(
                        location = location,
                        items = pendingItemsToEncrypt,
                        deleteOriginals = pendingDeleteOriginals,
                        targetSubpath = pendingTargetSubpath
                    )
                }
            } else {
                val vaultKey = EncryptedDiskPasswordStore.buildVaultKey(location.folderPathOrUri)
                _vaultUnlockPrompt.value = VaultUnlockPromptState(
                    location = location,
                    vaultKey = vaultKey,
                    hasSavedPassword = diskPasswordStore.hasVaultPassword(vaultKey),
                    biometricAvailable = BiometricAuthHelper.canAuthenticate(appContext),
                    pendingItemsToEncrypt = pendingItemsToEncrypt,
                    pendingDeleteOriginals = pendingDeleteOriginals,
                    pendingTargetSubpath = pendingTargetSubpath
                )
            }
        }
    }

    fun submitVaultUnlockPassword(password: String, rememberPassword: Boolean = true) {
        val prompt = _vaultUnlockPrompt.value ?: return
        _vaultUnlockPrompt.value = prompt.copy(isUnlocking = true, errorMessage = null)
        viewModelScope.launch {
            try {
                val snap = vaultEngine.unlockVaultSnapshot(prompt.location, password)
                val vaultKey = prompt.vaultKey.ifBlank {
                    EncryptedDiskPasswordStore.buildVaultKey(prompt.location.folderPathOrUri)
                }
                if (rememberPassword) {
                    diskPasswordStore.saveVaultPassword(vaultKey, password)
                }
                _vaultUnlockPrompt.value = null
                _vaultSession.value = UnlockedVaultSession(
                    location = prompt.location,
                    manifest = snap.manifest,
                    entries = snap.entries,
                    folders = snap.folders,
                    currentSubpath = prompt.pendingTargetSubpath
                )
                if (prompt.pendingItemsToEncrypt.isNotEmpty()) {
                    encryptAndMoveItemsIntoVault(
                        location = prompt.location,
                        items = prompt.pendingItemsToEncrypt,
                        deleteOriginals = prompt.pendingDeleteOriginals,
                        targetSubpath = prompt.pendingTargetSubpath
                    )
                }
            } catch (e: VaultWrongPasswordException) {
                _vaultUnlockPrompt.value = prompt.copy(
                    isUnlocking = false,
                    errorMessage = e.message ?: "Şifre hatalı."
                )
            } catch (e: Exception) {
                _vaultUnlockPrompt.value = prompt.copy(
                    isUnlocking = false,
                    errorMessage = e.localizedMessage ?: "Şifreli klasör açılamadı."
                )
            }
        }
    }

    fun unlockVaultWithSavedPassword() {
        val prompt = _vaultUnlockPrompt.value ?: return
        val vaultKey = prompt.vaultKey.ifBlank {
            EncryptedDiskPasswordStore.buildVaultKey(prompt.location.folderPathOrUri)
        }
        val saved = diskPasswordStore.getVaultPassword(vaultKey)
        if (saved.isNullOrEmpty()) {
            _vaultUnlockPrompt.value = prompt.copy(
                hasSavedPassword = false,
                errorMessage = "Kayıtlı şifre bulunamadı. Lütfen şifrenizi girin."
            )
            return
        }
        submitVaultUnlockPassword(saved, rememberPassword = true)
    }

    fun forgetSavedVaultPassword() {
        val prompt = _vaultUnlockPrompt.value ?: return
        val vaultKey = prompt.vaultKey.ifBlank {
            EncryptedDiskPasswordStore.buildVaultKey(prompt.location.folderPathOrUri)
        }
        diskPasswordStore.deleteVaultPassword(vaultKey)
        _vaultUnlockPrompt.value = prompt.copy(
            hasSavedPassword = false,
            errorMessage = null
        )
    }

    fun dismissVaultUnlockPrompt() {
        _vaultUnlockPrompt.value = null
    }

    fun closeVaultSession() {
        lockAndCloseVault(autoLocked = true)
    }

    fun lockAndCloseVault(autoLocked: Boolean = false) {
        val current = _vaultSession.value
        if (current != null) {
            vaultEngine.lockVault(current.location.folderPathOrUri)
            showMessage(
                if (autoLocked) {
                    "'${current.location.name}' otomatik kilitlendi"
                } else {
                    "'${current.location.name}' kilitlendi"
                }
            )
        }
        vaultEngine.lockAllVaults()
        clearVaultPreviewArtifacts()
        _vaultSession.value = null
    }

    private fun clearVaultPreviewArtifacts() {
        vaultBackgroundDecryptJob?.cancel()
        vaultBackgroundDecryptJob = null
        activeVaultThumbJobs.values.forEach { it.cancel() }
        activeVaultThumbJobs.clear()
        _vaultThumbnails.value = emptyMap()
        cleanupTempPreviewDir("vault_preview")
        cleanupTempPreviewDir("vault_thumbs")
    }

    fun consumeVaultStatusMessage() {
        _vaultSession.update { it?.copy(statusMessage = null) }
    }

    // ---- Vault internal subfolder management ----

    fun navigateVaultSubpath(subpath: String) {
        _vaultSession.update { it?.copy(currentSubpath = subpath) }
    }

    fun createVaultSubfolder(folderName: String) {
        val session = _vaultSession.value ?: return
        viewModelScope.launch {
            _vaultSession.update { it?.copy(isLoading = true) }
            try {
                val updated = vaultEngine.createVaultSubfolder(
                    location = session.location,
                    parentPath = session.currentSubpath,
                    folderName = folderName
                )
                _vaultSession.update {
                    it?.copy(
                        entries = updated.entries,
                        folders = updated.folders,
                        isLoading = false,
                        statusMessage = "Klasör oluşturuldu: $folderName"
                    )
                }
            } catch (e: Exception) {
                _vaultSession.update {
                    it?.copy(
                        isLoading = false,
                        statusMessage = e.localizedMessage ?: "Klasör oluşturulamadı."
                    )
                }
            }
        }
    }

    fun renameVaultSubfolder(folderId: String, newName: String) {
        val session = _vaultSession.value ?: return
        viewModelScope.launch {
            _vaultSession.update { it?.copy(isLoading = true) }
            try {
                val updated = vaultEngine.renameVaultSubfolder(session.location, folderId, newName)
                _vaultSession.update {
                    it?.copy(
                        entries = updated.entries,
                        folders = updated.folders,
                        isLoading = false,
                        statusMessage = "Klasör yeniden adlandırıldı: $newName"
                    )
                }
            } catch (e: Exception) {
                _vaultSession.update {
                    it?.copy(
                        isLoading = false,
                        statusMessage = e.localizedMessage ?: "Klasör yeniden adlandırılamadı."
                    )
                }
            }
        }
    }

    fun deleteVaultSubfolder(folderFullPath: String) {
        val session = _vaultSession.value ?: return
        viewModelScope.launch {
            _vaultSession.update { it?.copy(isLoading = true) }
            try {
                val updated = vaultEngine.deleteVaultSubfolder(session.location, folderFullPath)
                val nextSubpath = if (session.currentSubpath == folderFullPath ||
                    session.currentSubpath.startsWith("$folderFullPath/")
                ) {
                    folderFullPath.substringBeforeLast('/', missingDelimiterValue = "")
                } else {
                    session.currentSubpath
                }
                _vaultSession.update {
                    it?.copy(
                        entries = updated.entries,
                        folders = updated.folders,
                        currentSubpath = nextSubpath,
                        isLoading = false,
                        statusMessage = "Klasör silindi"
                    )
                }
            } catch (e: Exception) {
                _vaultSession.update {
                    it?.copy(
                        isLoading = false,
                        statusMessage = e.localizedMessage ?: "Klasör silinemedi."
                    )
                }
            }
        }
    }

    fun moveVaultEntriesToSubfolder(entryIds: Set<String>, targetSubpath: String) {
        val session = _vaultSession.value ?: return
        if (entryIds.isEmpty()) return
        viewModelScope.launch {
            _vaultSession.update { it?.copy(isLoading = true) }
            try {
                val updated = vaultEngine.moveEntriesToSubfolder(session.location, entryIds, targetSubpath)
                val destLabel = targetSubpath.ifBlank { session.manifest.name }
                _vaultSession.update {
                    it?.copy(
                        entries = updated.entries,
                        folders = updated.folders,
                        isLoading = false,
                        statusMessage = "${entryIds.size} dosya '$destLabel' klasörüne taşındı"
                    )
                }
            } catch (e: Exception) {
                _vaultSession.update {
                    it?.copy(
                        isLoading = false,
                        statusMessage = e.localizedMessage ?: "Dosyalar taşınamadı."
                    )
                }
            }
        }
    }

    // ---- Encrypt & Move / Copy into Vault with explicit Delete-Originals prompt ----

    fun startMoveItemsToVault(items: List<FileManagerItem>) {
        val eligible = items.filter { !it.isEncryptedVault && !it.isReadOnly }
        if (eligible.isEmpty()) {
            showMessage("Şifreli klasöre eklemek için yazılabilir dosya seçin.")
            return
        }
        _moveToVaultPicker.value = MoveToVaultPickerState(itemsToEncrypt = eligible, isLoading = true)
        viewModelScope.launch {
            val discovered = discoverAllAvailableVaults()
            _discoveredVaults.value = discovered
            _moveToVaultPicker.update { cur ->
                cur?.copy(discoveredVaults = discovered, isLoading = false)
            }
        }
    }

    fun dismissMoveToVaultPicker() {
        _moveToVaultPicker.value = null
    }

    fun selectVaultForMove(location: VaultLocation) {
        val pending = _moveToVaultPicker.value?.itemsToEncrypt.orEmpty()
        _moveToVaultPicker.value = null
        if (pending.isEmpty()) return
        // Explicitly ask the user whether original files should be deleted or kept
        _pendingVaultEncryptConfirm.value = PendingVaultEncryptionConfirmState(
            location = location,
            items = pending,
            targetSubpath = ""
        )
    }

    fun createVaultAndMovePending(
        folderName: String,
        password: String,
        rememberPassword: Boolean = true,
        target: VaultStorageTarget? = null
    ) {
        val pending = _moveToVaultPicker.value?.itemsToEncrypt.orEmpty()
        _moveToVaultPicker.value = null
        viewModelScope.launch {
            try {
                val location = createVaultAtTarget(folderName, password, target)
                if (rememberPassword) {
                    val vaultKey = EncryptedDiskPasswordStore.buildVaultKey(location.folderPathOrUri)
                    diskPasswordStore.saveVaultPassword(vaultKey, password)
                }
                val unlocked = vaultEngine.openAlreadyUnlockedVaultSnapshot(location)
                if (unlocked != null) {
                    _vaultSession.value = UnlockedVaultSession(
                        location = location,
                        manifest = unlocked.manifest,
                        entries = unlocked.entries,
                        folders = unlocked.folders
                    )
                }
                refreshDiscoveredVaults()
                refresh()
                if (pending.isNotEmpty()) {
                    // Explicitly ask whether originals should be deleted or kept
                    _pendingVaultEncryptConfirm.value = PendingVaultEncryptionConfirmState(
                        location = location,
                        items = pending,
                        targetSubpath = ""
                    )
                }
            } catch (e: Exception) {
                showMessage(e.localizedMessage ?: "Şifreli klasör oluşturulamadı.")
            }
        }
    }

    fun confirmPendingVaultEncryption(deleteOriginals: Boolean) {
        val pending = _pendingVaultEncryptConfirm.value ?: return
        _pendingVaultEncryptConfirm.value = null
        openVaultLocation(
            location = pending.location,
            pendingItemsToEncrypt = pending.items,
            pendingDeleteOriginals = deleteOriginals,
            pendingTargetSubpath = pending.targetSubpath
        )
    }

    fun dismissPendingVaultEncryption() {
        _pendingVaultEncryptConfirm.value = null
    }

    private suspend fun discoverAllAvailableVaults(): List<VaultLocation> = withContext(Dispatchers.IO) {
        val roots = mutableListOf<Triple<File, String, String>>()
        roots.add(Triple(localClient.rootDir, MediaSourceConfig.LOCAL_DEVICE_ID, "Dahili Depolama"))
        _mountedRemovableVolumes.value.forEach { vol ->
            roots.add(Triple(File(vol.rootPath), vol.id, vol.name))
        }
        val localVaults = vaultEngine.discoverLocalVaults(roots, maxDepth = 3)

        // Also check folders of connected SAF USB sources
        val safVaults = mutableListOf<VaultLocation>()
        savedSources.value
            .filter { it.type == MediaSourceType.USB_STORAGE || it.type == MediaSourceType.INTERNAL_STORAGE }
            .forEach { src ->
                runCatching {
                    val listing = usbClient.listDirectory(src, src.treeUri, SortOrder.NAME_ASC)
                    listing.folders.forEach { f ->
                        if (f.isEncryptedVault || vaultEngine.isSafFolderVault(src, f.id)) {
                            safVaults.add(
                                VaultLocation(
                                    id = f.id,
                                    name = f.name,
                                    sourceId = src.id,
                                    sourceType = src.type,
                                    folderPathOrUri = f.id,
                                    storageLabel = src.name
                                )
                            )
                        }
                    }
                }
            }
        (localVaults + safVaults).distinctBy { it.folderPathOrUri }
    }

    /**
     * Encrypts each selected file (or directory tree) into the target Encrypted Folder (Vault),
     * stores its exact original path/source in the encrypted index, and deletes originals ONLY
     * when [deleteOriginals] is true.
     */
    fun encryptAndMoveItemsIntoVault(
        location: VaultLocation,
        items: List<FileManagerItem>,
        deleteOriginals: Boolean,
        targetSubpath: String = ""
    ) {
        viewModelScope.launch {
            _vaultSession.update { it?.copy(isLoading = true) }
            try {
                var encryptedFiles = 0
                val baseSubpath = targetSubpath.trim().trim('/')
                withContext(Dispatchers.IO) {
                    if (baseSubpath.isNotBlank()) {
                        vaultEngine.ensureVaultSubpathChain(location, baseSubpath)
                    }
                    items.forEach { item ->
                        if (item.sourceType == MediaSourceType.LOCAL_DEVICE_STORAGE) {
                            val file = localClient.resolveSafeDir(item.nativeId)
                            if (file.canonicalPath == File(location.folderPathOrUri).canonicalPath) {
                                return@forEach
                            }
                            if (file.isDirectory) {
                                val rootFolderSub = if (baseSubpath.isBlank()) file.name else "$baseSubpath/${file.name}"
                                vaultEngine.ensureVaultSubpathChain(location, rootFolderSub)
                                val allFiles = file.walkTopDown().filter { it.isFile }.toList()
                                allFiles.forEach { child ->
                                    val relParent = runCatching {
                                        child.parentFile?.relativeTo(file)?.path?.replace('\\', '/').orEmpty()
                                    }.getOrDefault("")
                                    val entrySub = if (relParent.isBlank() || relParent == ".") {
                                        rootFolderSub
                                    } else {
                                        "$rootFolderSub/$relParent"
                                    }
                                    vaultEngine.ensureVaultSubpathChain(location, entrySub)
                                    val mime = MediaFileClassifier.guessMimeType(child.name, "application/octet-stream")
                                    child.inputStream().use { input ->
                                        vaultEngine.encryptStreamIntoVault(
                                            location = location,
                                            originalName = child.name,
                                            mimeType = mime,
                                            originalSizeBytes = child.length(),
                                            originalSourceId = item.sourceId,
                                            originalSourceType = MediaSourceType.LOCAL_DEVICE_STORAGE,
                                            originalParentPath = child.parentFile?.absolutePath ?: item.parentFolderId.orEmpty(),
                                            originalFullPath = child.absolutePath,
                                            inputStream = input,
                                            vaultSubpath = entrySub
                                        )
                                    }
                                    if (deleteOriginals && !child.delete()) {
                                        throw IOException("Şifrelendi ancak kaynak dosya silinemedi: ${child.name}")
                                    }
                                    encryptedFiles++
                                }
                                if (deleteOriginals) {
                                    file.deleteRecursively()
                                }
                            } else if (file.isFile) {
                                file.inputStream().use { input ->
                                    vaultEngine.encryptStreamIntoVault(
                                        location = location,
                                        originalName = item.name,
                                        mimeType = item.mimeType,
                                        originalSizeBytes = file.length(),
                                        originalSourceId = item.sourceId,
                                        originalSourceType = MediaSourceType.LOCAL_DEVICE_STORAGE,
                                        originalParentPath = file.parentFile?.absolutePath ?: item.parentFolderId.orEmpty(),
                                        originalFullPath = file.absolutePath,
                                        inputStream = input,
                                        vaultSubpath = baseSubpath
                                    )
                                }
                                if (deleteOriginals && !file.delete()) {
                                    throw IOException("Şifrelendi ancak kaynak dosya silinemedi: ${file.name}")
                                }
                                encryptedFiles++
                            }
                        } else if (!item.isDirectory) {
                            val bytes = fileTransferEngine.readItemBytes(item)
                            bytes.inputStream().use { input ->
                                vaultEngine.encryptStreamIntoVault(
                                    location = location,
                                    originalName = item.name,
                                    mimeType = item.mimeType,
                                    originalSizeBytes = bytes.size.toLong(),
                                    originalSourceId = item.sourceId,
                                    originalSourceType = item.sourceType,
                                    originalParentPath = item.parentFolderId.orEmpty(),
                                    originalFullPath = item.nativeId,
                                    inputStream = input,
                                    vaultSubpath = baseSubpath
                                )
                            }
                            if (deleteOriginals) {
                                fileTransferEngine.deleteItems(listOf(item)) { _, _, _ -> }
                            }
                            encryptedFiles++
                        }
                    }
                }
                clearSelection()
                val statusMsg = if (deleteOriginals) {
                    "$encryptedFiles dosya şifrelendi ve orijinal konumundan silindi"
                } else {
                    "$encryptedFiles dosya şifrelendi (orijinal dosyalar korundu)"
                }
                val refreshed = vaultEngine.openAlreadyUnlockedVaultSnapshot(location)
                if (refreshed != null) {
                    val curSub = _vaultSession.value?.currentSubpath ?: baseSubpath
                    _vaultSession.value = UnlockedVaultSession(
                        location = location,
                        manifest = refreshed.manifest,
                        entries = refreshed.entries,
                        folders = refreshed.folders,
                        currentSubpath = curSub,
                        isLoading = false,
                        statusMessage = statusMsg
                    )
                }
                showMessage(statusMsg)
                refresh()
            } catch (e: Exception) {
                _vaultSession.update {
                    it?.copy(
                        isLoading = false,
                        statusMessage = e.localizedMessage ?: "Dosyalar şifrelenemedi."
                    )
                }
            }
        }
    }

    /**
     * Decrypts vault entries back to their original folder (or fallback local root if original path
     * is unavailable), optionally removing them from the vault.
     */
    fun decryptVaultEntriesToOriginal(
        entries: List<VaultEntryRecord>,
        removeFromVault: Boolean
    ) {
        val session = _vaultSession.value ?: return
        if (entries.isEmpty()) return
        viewModelScope.launch {
            _vaultSession.update { it?.copy(isLoading = true) }
            try {
                var restoredCount = 0
                withContext(Dispatchers.IO) {
                    entries.forEach { entry ->
                        when (entry.originalSourceType) {
                            MediaSourceType.LOCAL_DEVICE_STORAGE -> {
                                val targetDir = runCatching {
                                    val dir = File(entry.originalParentPath)
                                    if (!dir.exists()) dir.mkdirs()
                                    localClient.resolveSafeDir(dir.absolutePath)
                                }.getOrElse { localClient.rootDir }
                                val destFile = localClient.resolveUniqueTarget(targetDir, entry.originalName)
                                vaultEngine.decryptEntryToFile(session.location, entry, destFile)
                            }
                            MediaSourceType.USB_STORAGE, MediaSourceType.INTERNAL_STORAGE -> {
                                val src = findAllExternalSources().firstOrNull { it.id == entry.originalSourceId }
                                if (src != null && entry.originalParentPath.isNotBlank()) {
                                    val baos = java.io.ByteArrayOutputStream()
                                    vaultEngine.decryptEntryToStream(session.location, entry.entryId, baos)
                                    usbClient.createDocument(
                                        source = src,
                                        parentUriString = entry.originalParentPath,
                                        fileName = entry.originalName,
                                        mimeType = entry.mimeType,
                                        bytes = baos.toByteArray()
                                    )
                                } else {
                                    val destFile = localClient.resolveUniqueTarget(localClient.rootDir, entry.originalName)
                                    vaultEngine.decryptEntryToFile(session.location, entry, destFile)
                                }
                            }
                            else -> {
                                val destFile = localClient.resolveUniqueTarget(localClient.rootDir, entry.originalName)
                                vaultEngine.decryptEntryToFile(session.location, entry, destFile)
                            }
                        }
                        if (removeFromVault) {
                            vaultEngine.deleteEntry(session.location, entry.entryId)
                        }
                        restoredCount++
                    }
                }
                val refreshed = vaultEngine.openAlreadyUnlockedVaultSnapshot(session.location)
                if (refreshed != null) {
                    _vaultSession.value = UnlockedVaultSession(
                        location = session.location,
                        manifest = refreshed.manifest,
                        entries = refreshed.entries,
                        folders = refreshed.folders,
                        currentSubpath = session.currentSubpath,
                        isLoading = false,
                        statusMessage = "$restoredCount dosya şifresi çözülerek ana/orijinal konumuna geri alındı"
                    )
                }
                refresh()
            } catch (e: Exception) {
                _vaultSession.update {
                    it?.copy(
                        isLoading = false,
                        statusMessage = e.localizedMessage ?: "Şifre çözme başarısız."
                    )
                }
            }
        }
    }

    fun openPickerToDecryptVaultEntries(
        entries: List<VaultEntryRecord>,
        removeFromVault: Boolean
    ) {
        if (entries.isEmpty()) return
        openInAppPicker(
            mode = InAppPickerMode.PICK_FOLDER,
            title = "Şifresi Çözülecek Hedef Yolu Seçin",
            confirmLabel = "Buraya Çıkar",
            action = InAppPickerAction.DecryptVaultEntriesToFolder(entries, removeFromVault)
        )
    }

    fun openPickerToAddFilesToVault() {
        val session = _vaultSession.value ?: return
        openInAppPicker(
            mode = InAppPickerMode.PICK_FILES_MULTI,
            title = "Şifrelenecek Dosyaları Seçin",
            confirmLabel = "Devam Et",
            action = InAppPickerAction.AddFilesToVault(
                vaultLocation = session.location,
                targetSubpath = session.currentSubpath
            )
        )
    }

    fun deleteVaultEntries(entries: List<VaultEntryRecord>) {
        val session = _vaultSession.value ?: return
        if (entries.isEmpty()) return
        viewModelScope.launch {
            _vaultSession.update { it?.copy(isLoading = true) }
            try {
                var remaining = session.entries
                entries.forEach { entry ->
                    remaining = vaultEngine.deleteEntry(session.location, entry.entryId)
                }
                _vaultSession.update {
                    it?.copy(
                        entries = remaining,
                        isLoading = false,
                        statusMessage = "${entries.size} şifreli dosya kalıcı olarak silindi"
                    )
                }
            } catch (e: Exception) {
                _vaultSession.update {
                    it?.copy(
                        isLoading = false,
                        statusMessage = e.localizedMessage ?: "Dosya silinemedi."
                    )
                }
            }
        }
    }

    private fun vaultTempPreviewFileFor(session: UnlockedVaultSession, entry: VaultEntryRecord): File {
        val vaultHash = EncryptedDiskPasswordStore.buildVaultKey(session.location.folderPathOrUri).take(12)
        val previewDir = File(appContext.cacheDir, "vault_preview/$vaultHash").apply { mkdirs() }
        val safeName = entry.originalName.replace(Regex("[/\\\\:*?\"<>|]"), "_")
        return File(previewDir, "${entry.entryId.take(12)}_$safeName")
    }

    private fun vaultThumbFileFor(session: UnlockedVaultSession, entry: VaultEntryRecord): File {
        val vaultHash = EncryptedDiskPasswordStore.buildVaultKey(session.location.folderPathOrUri).take(12)
        val thumbDir = File(appContext.cacheDir, "vault_thumbs/$vaultHash").apply { mkdirs() }
        return File(thumbDir, "${entry.entryId.take(16)}.jpg")
    }

    private suspend fun ensureVaultEntryDecryptedForPreview(entryId: String): File? {
        val session = _vaultSession.value ?: return null
        val entry = session.entries.firstOrNull { it.entryId == entryId } ?: return null
        val tempFile = vaultTempPreviewFileFor(session, entry)
        if (tempFile.isFile && tempFile.length() > 0L) {
            return tempFile
        }
        return runCatching {
            vaultEngine.decryptEntryToFile(session.location, entry, tempFile)
            tempFile
        }.getOrNull()
    }

    fun ensureVaultEntryThumbnail(entry: VaultEntryRecord) {
        val session = _vaultSession.value ?: return
        val isImg = MediaFileClassifier.isImage(entry.originalName, entry.mimeType)
        val isVid = MediaFileClassifier.isVideo(entry.originalName, entry.mimeType)
        val ext = MediaFileClassifier.extensionOf(entry.originalName).lowercase()
        val isPdf = ext == "pdf" || entry.mimeType.equals("application/pdf", ignoreCase = true)
        val isOfficeText = ext in setOf("docx", "docm", "doc", "rtf", "odt", "epub")
        val isPlainText = ext in setOf("txt", "md", "markdown", "json", "csv", "tsv", "xml", "log", "ini", "yaml", "yml", "kt", "java", "py", "js", "ts", "html", "htm", "css") ||
            entry.mimeType.startsWith("text/", ignoreCase = true)
        if (!isImg && !isVid && !isPdf && !isPlainText && !isOfficeText) return

        val existing = _vaultThumbnails.value[entry.entryId]
        if (existing != null &&
            ((existing.localFilePath != null && File(existing.localFilePath).isFile) || !existing.textSnippet.isNullOrBlank())
        ) {
            return
        }
        if (activeVaultThumbJobs[entry.entryId]?.isActive == true) return

        val job = viewModelScope.launch(Dispatchers.IO) {
            vaultThumbSemaphore.withPermit {
                val activeSession = _vaultSession.value ?: return@withPermit
                if (activeSession.location.folderPathOrUri != session.location.folderPathOrUri) return@withPermit
                val thumbFile = vaultThumbFileFor(activeSession, entry)
                if (!isPlainText && thumbFile.isFile && thumbFile.length() > 0L) {
                    _vaultThumbnails.update { it + (entry.entryId to VaultThumbInfo(localFilePath = thumbFile.absolutePath)) }
                    return@withPermit
                }
                try {
                    val tempFile = vaultTempPreviewFileFor(activeSession, entry)
                    if (!tempFile.isFile || tempFile.length() == 0L) {
                        vaultEngine.decryptEntryToFile(activeSession.location, entry, tempFile)
                    }
                    when {
                        isImg -> {
                            val decoded = decodeDownsampledBitmap(tempFile, maxEdgePx = 480)
                            if (decoded != null) {
                                FileOutputStream(thumbFile).use { out ->
                                    decoded.compress(Bitmap.CompressFormat.JPEG, 85, out)
                                }
                                decoded.recycle()
                                _vaultThumbnails.update {
                                    it + (entry.entryId to VaultThumbInfo(localFilePath = thumbFile.absolutePath))
                                }
                            }
                        }
                        isVid -> {
                            val retriever = MediaMetadataRetriever()
                            try {
                                retriever.setDataSource(tempFile.absolutePath)
                                val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                                val preferredSec = videoThumbnailSeconds.value
                                val frameTimeUs = if (preferredSec > 0) {
                                    val reqUs = preferredSec.toLong() * 1_000_000L
                                    if (durMs != null && durMs > 1_000L) {
                                        minOf(reqUs, (durMs - 500L).coerceAtLeast(0L) * 1_000L)
                                    } else {
                                        reqUs
                                    }
                                } else {
                                    if (durMs != null && durMs > 2_000L) (durMs * 1000L / 5L).coerceAtMost(8_000_000L) else 0L
                                }
                                val rawFrame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                                    runCatching {
                                        retriever.getScaledFrameAtTime(
                                            frameTimeUs,
                                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                                            480,
                                            480
                                        )
                                    }.getOrNull()
                                } else {
                                    null
                                } ?: retriever.getFrameAtTime(frameTimeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                                    ?: retriever.getFrameAtTime(frameTimeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                                    ?: retriever.getFrameAtTime(0L)
                                if (rawFrame != null) {
                                    val scaled = scaleBitmapMaxEdge(rawFrame, maxEdgePx = 480)
                                    FileOutputStream(thumbFile).use { out ->
                                        scaled.compress(Bitmap.CompressFormat.JPEG, 85, out)
                                    }
                                    if (scaled !== rawFrame) scaled.recycle()
                                    rawFrame.recycle()
                                    _vaultThumbnails.update {
                                        it + (entry.entryId to VaultThumbInfo(localFilePath = thumbFile.absolutePath, durationMillis = durMs))
                                    }
                                }
                            } finally {
                                runCatching { retriever.release() }
                            }
                        }
                        isPdf -> {
                            val bmp = renderPdfFirstPageBitmap(tempFile, maxEdgePx = 480)
                            if (bmp != null) {
                                FileOutputStream(thumbFile).use { out ->
                                    bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
                                }
                                bmp.recycle()
                                _vaultThumbnails.update {
                                    it + (entry.entryId to VaultThumbInfo(localFilePath = thumbFile.absolutePath))
                                }
                            }
                        }
                        isOfficeText -> {
                            val snippet = runCatching {
                                if (tempFile.length() > 16L * 1024 * 1024) return@runCatching ""
                                val rawBytes = tempFile.readBytes()
                                val extracted = when (ext) {
                                    "docx", "docm" -> OfficeDocumentCodec.extractDocxText(rawBytes)
                                    "doc" -> OfficeDocumentCodec.extractDocText(rawBytes)
                                    "rtf" -> OfficeDocumentCodec.extractRtfText(rawBytes)
                                    "odt" -> OfficeDocumentCodec.extractOdtText(rawBytes)
                                    "epub" -> OfficeDocumentCodec.extractEpubText(rawBytes)
                                    else -> ""
                                }
                                extracted.trim().take(280)
                            }.getOrDefault("")
                            if (snippet.isNotBlank()) {
                                _vaultThumbnails.update {
                                    it + (entry.entryId to VaultThumbInfo(textSnippet = snippet))
                                }
                            }
                        }
                        isPlainText -> {
                            val snippet = runCatching {
                                val headLen = minOf(tempFile.length(), 1024L).toInt().coerceAtLeast(0)
                                val headBytes = ByteArray(headLen)
                                tempFile.inputStream().use { it.read(headBytes) }
                                OfficeDocumentCodec.decodeTextSmart(headBytes).trim().take(280)
                            }.getOrDefault("")
                            if (snippet.isNotBlank()) {
                                _vaultThumbnails.update {
                                    it + (entry.entryId to VaultThumbInfo(textSnippet = snippet))
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                    // Best-effort thumbnail generation; card falls back cleanly to media icon
                } finally {
                    activeVaultThumbJobs.remove(entry.entryId)
                }
            }
        }
        activeVaultThumbJobs[entry.entryId] = job
    }

    private fun renderPdfFirstPageBitmap(pdfFile: File, maxEdgePx: Int): Bitmap? {
        return runCatching {
            ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    if (renderer.pageCount <= 0) return@use null
                    renderer.openPage(0).use { page ->
                        val pageW = page.width.coerceAtLeast(1)
                        val pageH = page.height.coerceAtLeast(1)
                        val scale = maxEdgePx.toFloat() / maxOf(pageW, pageH).toFloat()
                        val w = (pageW * scale).toInt().coerceAtLeast(1)
                        val h = (pageH * scale).toInt().coerceAtLeast(1)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        val canvas = Canvas(bmp)
                        canvas.drawColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bmp
                    }
                }
            }
        }.getOrNull()
    }

    private fun decodeDownsampledBitmap(file: File, maxEdgePx: Int): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val decoded = runCatching {
                val source = ImageDecoder.createSource(file)
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val w = info.size.width
                    val h = info.size.height
                    if (w > 0 && h > 0) {
                        val maxSide = maxOf(w, h)
                        if (maxSide > maxEdgePx) {
                            val ratio = maxEdgePx.toFloat() / maxSide.toFloat()
                            decoder.setTargetSize(
                                (w * ratio).toInt().coerceAtLeast(1),
                                (h * ratio).toInt().coerceAtLeast(1)
                            )
                        }
                    }
                }
            }.getOrNull()
            if (decoded != null) return decoded
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while ((bounds.outWidth / sample) > maxEdgePx * 2 || (bounds.outHeight / sample) > maxEdgePx * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
        val scaled = scaleBitmapMaxEdge(bmp, maxEdgePx)
        if (scaled !== bmp) bmp.recycle()
        return scaled
    }

    private fun scaleBitmapMaxEdge(src: Bitmap, maxEdgePx: Int): Bitmap {
        val maxSide = maxOf(src.width, src.height)
        if (maxSide <= maxEdgePx) return src
        val ratio = maxEdgePx.toFloat() / maxSide.toFloat()
        val w = (src.width * ratio).toInt().coerceAtLeast(1)
        val h = (src.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, w, h, true)
    }

    private fun buildVaultDriveVideo(entry: VaultEntryRecord, decryptedFile: File?): DriveVideo {
        val thumbInfo = _vaultThumbnails.value[entry.entryId]
        return DriveVideo(
            id = MediaFileClassifier.safeStableId("vaultv", entry.entryId),
            name = entry.originalName,
            mimeType = MediaFileClassifier.guessMimeType(entry.originalName, "video/mp4"),
            sizeBytes = decryptedFile?.length() ?: entry.originalSizeBytes,
            modifiedTime = null,
            driveThumbnailLink = null,
            hasDriveThumbnail = false,
            width = null,
            height = null,
            durationMillis = thumbInfo?.durationMillis,
            fileExtension = MediaFileClassifier.extensionOf(entry.originalName).ifBlank { null },
            customStreamUrl = decryptedFile?.let { Uri.fromFile(it).toString() }.orEmpty(),
            sourceId = MediaSourceConfig.LOCAL_DEVICE_ID,
            nativeId = "$VAULT_ENTRY_PREFIX${entry.entryId}"
        )
    }

    private fun buildVaultDriveImage(entry: VaultEntryRecord, decryptedFile: File?): DriveImage {
        return DriveImage(
            id = MediaFileClassifier.safeStableId("vaulti", entry.entryId),
            name = entry.originalName,
            mimeType = MediaFileClassifier.guessMimeType(entry.originalName, "image/jpeg"),
            sizeBytes = decryptedFile?.length() ?: entry.originalSizeBytes,
            modifiedTime = null,
            driveThumbnailLink = null,
            hasDriveThumbnail = false,
            width = null,
            height = null,
            fileExtension = MediaFileClassifier.extensionOf(entry.originalName).ifBlank { null },
            customMediaUrl = decryptedFile?.let { Uri.fromFile(it).toString() }.orEmpty(),
            sourceId = MediaSourceConfig.LOCAL_DEVICE_ID,
            nativeId = "$VAULT_ENTRY_PREFIX${entry.entryId}"
        )
    }

    private fun decryptVaultVideoAndSelectQueueIndex(index: Int, entryId: String) {
        viewModelScope.launch {
            val decrypted = ensureVaultEntryDecryptedForPreview(entryId)
            if (decrypted == null) {
                showMessage("Şifreli video oynatılamadı.")
                return@launch
            }
            val uriStr = Uri.fromFile(decrypted).toString()
            _playerSession.update { session ->
                if (session == null || index !in session.queue.indices) session
                else {
                    val updatedQueue = session.queue.mapIndexed { i, vid ->
                        if (i == index) vid.copy(customStreamUrl = uriStr, sizeBytes = decrypted.length()) else vid
                    }
                    session.copy(queue = updatedQueue, currentIndex = index)
                }
            }
            preDecryptAdjacentVaultVideo(index + 1)
        }
    }

    private fun preDecryptAdjacentVaultVideo(index: Int) {
        val session = _playerSession.value ?: return
        val nextVid = session.queue.getOrNull(index) ?: return
        val nextNativeId = nextVid.nativeId.orEmpty()
        if (!nextNativeId.startsWith(VAULT_ENTRY_PREFIX) || !nextVid.customStreamUrl.isNullOrBlank()) return
        val entryId = nextNativeId.removePrefix(VAULT_ENTRY_PREFIX)
        viewModelScope.launch(Dispatchers.IO) {
            val file = ensureVaultEntryDecryptedForPreview(entryId) ?: return@launch
            val uriStr = Uri.fromFile(file).toString()
            _playerSession.update { cur ->
                if (cur == null) null
                else cur.copy(
                    queue = cur.queue.map { vid ->
                        if (vid.nativeId == nextNativeId) vid.copy(customStreamUrl = uriStr, sizeBytes = file.length())
                        else vid
                    }
                )
            }
        }
    }

    private fun updateVaultImageInSession(entryId: String, file: File) {
        val uriStr = Uri.fromFile(file).toString()
        val marker = "$VAULT_ENTRY_PREFIX$entryId"
        _imageSession.update { cur ->
            if (cur == null) null
            else cur.copy(
                images = cur.images.map { img ->
                    if (img.nativeId == marker) img.copy(customMediaUrl = uriStr, sizeBytes = file.length())
                    else img
                }
            )
        }
    }

    fun previewVaultEntry(entry: VaultEntryRecord) {
        val session = _vaultSession.value ?: return
        viewModelScope.launch {
            _vaultSession.update { it?.copy(isLoading = true) }
            try {
                val tempFile = vaultTempPreviewFileFor(session, entry)
                if (!tempFile.isFile || tempFile.length() == 0L) {
                    vaultEngine.decryptEntryToFile(session.location, entry, tempFile)
                }
                _vaultSession.update { it?.copy(isLoading = false) }

                when {
                    MediaFileClassifier.isVideo(entry.originalName, entry.mimeType) -> {
                        val allVideos = session.entries.filter {
                            MediaFileClassifier.isVideo(it.originalName, it.mimeType)
                        }
                        val queue = allVideos.map { vEntry ->
                            val cachedFile = if (vEntry.entryId == entry.entryId) {
                                tempFile
                            } else {
                                vaultTempPreviewFileFor(session, vEntry).takeIf { it.isFile && it.length() > 0L }
                            }
                            buildVaultDriveVideo(vEntry, cachedFile)
                        }
                        val startIndex = allVideos.indexOfFirst { it.entryId == entry.entryId }.coerceAtLeast(0)
                        // Seed thumbnails into player queue view
                        val thumbUpdates = buildMap<String, ThumbnailState> {
                            allVideos.forEach { vEntry ->
                                val t = _vaultThumbnails.value[vEntry.entryId]
                                val thumbPath = t?.localFilePath
                                if (thumbPath != null && File(thumbPath).isFile) {
                                    val stableId = MediaFileClassifier.safeStableId("vaultv", vEntry.entryId)
                                    put(
                                        stableId,
                                        ThumbnailState.Ready(
                                            localFilePath = thumbPath,
                                            source = ThumbnailSource.EXTRACTED_FRAME,
                                            extractedDurationMillis = t.durationMillis
                                        )
                                    )
                                }
                            }
                        }
                        if (thumbUpdates.isNotEmpty()) {
                            _thumbnailStates.update { it + thumbUpdates }
                        }
                        _playerSession.value = PlayerSessionState(queue = queue, currentIndex = startIndex)
                        preDecryptAdjacentVaultVideo(startIndex + 1)
                    }

                    MediaFileClassifier.isImage(entry.originalName, entry.mimeType) -> {
                        val allImages = session.entries.filter {
                            MediaFileClassifier.isImage(it.originalName, it.mimeType)
                        }
                        val gallery = allImages.map { iEntry ->
                            val cachedFile = if (iEntry.entryId == entry.entryId) {
                                tempFile
                            } else {
                                vaultTempPreviewFileFor(session, iEntry).takeIf { it.isFile && it.length() > 0L }
                            }
                            buildVaultDriveImage(iEntry, cachedFile)
                        }
                        val startIndex = allImages.indexOfFirst { it.entryId == entry.entryId }.coerceAtLeast(0)
                        // Seed already-generated vault thumbnails for instant swipe placeholders
                        val thumbUpdates = buildMap<String, ThumbnailState> {
                            allImages.forEach { iEntry ->
                                val t = _vaultThumbnails.value[iEntry.entryId]
                                val thumbPath = t?.localFilePath
                                if (thumbPath != null && File(thumbPath).isFile) {
                                    val stableId = MediaFileClassifier.safeStableId("vaulti", iEntry.entryId)
                                    put(
                                        stableId,
                                        ThumbnailState.Ready(
                                            localFilePath = thumbPath,
                                            source = ThumbnailSource.EXTRACTED_FRAME
                                        )
                                    )
                                }
                            }
                        }
                        if (thumbUpdates.isNotEmpty()) {
                            _thumbnailStates.update { it + thumbUpdates }
                        }
                        _imageSession.value = ImageViewerSessionState(images = gallery, currentIndex = startIndex)

                        // Background-decrypt remaining vault images (nearest first) for seamless swiping & slideshow
                        vaultBackgroundDecryptJob?.cancel()
                        vaultBackgroundDecryptJob = viewModelScope.launch(Dispatchers.IO) {
                            val ordered = allImages.withIndex()
                                .filter { it.value.entryId != entry.entryId }
                                .sortedBy { kotlin.math.abs(it.index - startIndex) }
                                .map { it.value }
                            for (imgEntry in ordered) {
                                if (_imageSession.value == null || _vaultSession.value == null) break
                                val decFile = ensureVaultEntryDecryptedForPreview(imgEntry.entryId) ?: continue
                                updateVaultImageInSession(imgEntry.entryId, decFile)
                            }
                        }
                    }

                    archiveEngine.detectFormat(entry.originalName) != null -> {
                        val archiveItem = FileManagerItem(
                            key = "vault_arc_${entry.entryId}",
                            kind = ManagedItemKind.DOCUMENT,
                            sourceId = MediaSourceConfig.TEMP_PREVIEW_ID,
                            sourceType = MediaSourceType.LOCAL_DEVICE_STORAGE,
                            nativeId = tempFile.absolutePath,
                            name = entry.originalName,
                            mimeType = entry.mimeType,
                            sizeBytes = tempFile.length(),
                            modifiedTime = null,
                            parentFolderId = tempFile.parent,
                            isReadOnly = true
                        )
                        openArchiveItem(archiveItem)
                    }

                    else -> {
                        openTempPreviewFile(tempFile, entry.originalName, entry.mimeType)
                    }
                }
            } catch (e: Exception) {
                _vaultSession.update {
                    it?.copy(
                        isLoading = false,
                        statusMessage = e.localizedMessage ?: "Dosya açılamadı."
                    )
                }
            }
        }
    }

    // ============================================================================================
    // ARCHIVE MANAGER (ZIP, RAR, TAR, TAR.GZ, GZ)
    // ============================================================================================

    fun openArchiveItem(item: FileManagerItem) {
        _archiveSession.value = ArchiveViewerSessionState(
            archiveItem = item,
            isLoading = true
        )
        viewModelScope.launch {
            try {
                val (localFile, isDirect) = withContext(Dispatchers.IO) {
                    if (item.sourceId == MediaSourceConfig.TEMP_PREVIEW_ID) {
                        resolveTempPreviewFile(item.nativeId) to false
                    } else if (item.sourceType == MediaSourceType.LOCAL_DEVICE_STORAGE) {
                        val resolved = runCatching { localClient.resolveSafeDir(item.nativeId) }
                            .getOrElse { resolveTempPreviewFile(item.nativeId) }
                        resolved to (resolved.canonicalPath.startsWith(appContext.cacheDir.canonicalPath).not())
                    } else {
                        val stageDir = File(appContext.cacheDir, "archive_stage").apply { mkdirs() }
                        val safeName = item.name.replace(Regex("[/\\\\:*?\"<>|]"), "_")
                        val staged = File(stageDir, "${MediaFileClassifier.safeStableId("arc", item.nativeId).take(12)}_$safeName")
                        val bytes = fileTransferEngine.readItemBytes(item)
                        staged.writeBytes(bytes)
                        staged to false
                    }
                }
                val inspection = archiveEngine.inspectArchive(localFile, item.name)
                _archiveSession.value = ArchiveViewerSessionState(
                    archiveItem = item,
                    localArchiveFile = localFile,
                    isDirectLocalFile = isDirect,
                    inspection = inspection,
                    isLoading = false,
                    needsPasswordPrompt = inspection.isEncrypted && inspection.format == ArchiveFormat.ZIP
                )
            } catch (e: Exception) {
                _archiveSession.update {
                    it?.copy(
                        isLoading = false,
                        errorMessage = e.localizedMessage ?: "Arşiv açılamadı."
                    )
                }
            }
        }
    }

    fun closeArchiveViewer() {
        _archiveSession.value = null
        cleanupTempPreviewDir("archive_preview")
    }

    fun consumeArchiveStatusMessage() {
        _archiveSession.update { it?.copy(statusMessage = null) }
    }

    fun navigateArchiveSubpath(subpath: String) {
        _archiveSession.update {
            it?.copy(currentSubpath = subpath.trim('/'), selectedEntryPaths = emptySet())
        }
    }

    fun toggleArchiveEntrySelection(entryPath: String) {
        _archiveSession.update { cur ->
            cur ?: return@update null
            val next = if (entryPath in cur.selectedEntryPaths) {
                cur.selectedEntryPaths - entryPath
            } else {
                cur.selectedEntryPaths + entryPath
            }
            cur.copy(selectedEntryPaths = next)
        }
    }

    fun clearArchiveEntrySelection() {
        _archiveSession.update { it?.copy(selectedEntryPaths = emptySet()) }
    }

    fun setArchivePassword(password: String) {
        _archiveSession.update {
            it?.copy(password = password, needsPasswordPrompt = false, errorMessage = null)
        }
    }

    fun extractActiveArchiveToDefaultFolder(
        selectedPaths: Set<String>? = null,
        createSubfolder: Boolean = true
    ) {
        val session = _archiveSession.value ?: return
        val localFile = session.localArchiveFile ?: return
        val destDir = if (session.isDirectLocalFile) {
            localFile.parentFile ?: localClient.rootDir
        } else {
            localClient.rootDir
        }
        extractActiveArchiveToDirectory(destDir, selectedPaths, createSubfolder)
    }

    fun openPickerToExtractActiveArchive(
        selectedPaths: Set<String>? = null,
        createSubfolder: Boolean = true
    ) {
        openInAppPicker(
            mode = InAppPickerMode.PICK_FOLDER,
            title = "Arşivin Çıkarılacağı Klasörü Seçin",
            confirmLabel = "Buraya Çıkar",
            action = InAppPickerAction.ExtractArchiveToFolder(selectedPaths, createSubfolder)
        )
    }

    private fun extractActiveArchiveToDirectory(
        destDir: File,
        selectedPaths: Set<String>?,
        createSubfolder: Boolean
    ) {
        val session = _archiveSession.value ?: return
        val localFile = session.localArchiveFile ?: return
        viewModelScope.launch {
            _archiveSession.update { it?.copy(isWorking = true) }
            try {
                val outDir = archiveEngine.extractArchive(
                    archiveFile = localFile,
                    destDir = destDir,
                    displayName = session.archiveItem.name,
                    selectedPaths = selectedPaths,
                    password = session.password,
                    createSubfolder = createSubfolder
                )
                _archiveSession.update {
                    it?.copy(
                        isWorking = false,
                        selectedEntryPaths = emptySet(),
                        statusMessage = "Arşiv çıkarıldı: ${outDir.name}"
                    )
                }
                refresh()
            } catch (e: ArchivePasswordRequiredException) {
                _archiveSession.update {
                    it?.copy(
                        isWorking = false,
                        needsPasswordPrompt = true,
                        statusMessage = e.message ?: "Arşiv şifresi gerekli."
                    )
                }
            } catch (e: Exception) {
                _archiveSession.update {
                    it?.copy(
                        isWorking = false,
                        statusMessage = e.localizedMessage ?: "Arşiv çıkarılamadı."
                    )
                }
            }
        }
    }

    fun previewArchiveEntry(entryPath: String) {
        val session = _archiveSession.value ?: return
        val localFile = session.localArchiveFile ?: return
        viewModelScope.launch {
            _archiveSession.update { it?.copy(isWorking = true) }
            try {
                val previewDir = File(appContext.cacheDir, "archive_preview").apply { mkdirs() }
                val extracted = archiveEngine.extractSingleEntryToFile(
                    archiveFile = localFile,
                    entryPath = entryPath,
                    targetDir = previewDir,
                    displayName = session.archiveItem.name,
                    password = session.password
                )
                _archiveSession.update { it?.copy(isWorking = false) }
                val mime = MediaFileClassifier.guessMimeType(extracted.name, "application/octet-stream")
                openTempPreviewFile(extracted, extracted.name, mime)
            } catch (e: ArchivePasswordRequiredException) {
                _archiveSession.update {
                    it?.copy(
                        isWorking = false,
                        needsPasswordPrompt = true,
                        statusMessage = e.message ?: "Arşiv şifresi gerekli."
                    )
                }
            } catch (e: Exception) {
                _archiveSession.update {
                    it?.copy(
                        isWorking = false,
                        statusMessage = e.localizedMessage ?: "Arşiv öğesi açılamadı."
                    )
                }
            }
        }
    }

    fun openPickerToAddFilesToActiveArchive() {
        val session = _archiveSession.value ?: return
        if (!session.canModifyArchive) {
            _archiveSession.update {
                it?.copy(statusMessage = "Bu arşiv biçimine doğrudan dosya eklenemiyor; 'ZIP Olarak Tekrar Paketle' kullanın.")
            }
            return
        }
        openInAppPicker(
            mode = InAppPickerMode.PICK_FILES_MULTI,
            title = "ZIP Arşivine Eklenecek Dosyaları Seçin",
            confirmLabel = "Arşive Ekle",
            action = InAppPickerAction.AddFilesToActiveArchive
        )
    }

    fun removeSelectedEntriesFromActiveArchive() {
        val session = _archiveSession.value ?: return
        val localFile = session.localArchiveFile ?: return
        val targets = session.selectedEntryPaths.toList()
        if (targets.isEmpty() || !session.canModifyArchive) return
        viewModelScope.launch {
            _archiveSession.update { it?.copy(isWorking = true) }
            try {
                archiveEngine.removeEntriesFromZip(localFile, targets)
                syncModifiedArchiveBackToSource(session, localFile)
                val updatedInspection = archiveEngine.inspectArchive(localFile, session.archiveItem.name)
                _archiveSession.update {
                    it?.copy(
                        inspection = updatedInspection,
                        selectedEntryPaths = emptySet(),
                        isWorking = false,
                        statusMessage = "${targets.size} öğe arşivden silindi"
                    )
                }
                refresh()
            } catch (e: Exception) {
                _archiveSession.update {
                    it?.copy(
                        isWorking = false,
                        statusMessage = e.localizedMessage ?: "Öğeler arşivden silinemedi."
                    )
                }
            }
        }
    }

    fun repackActiveArchive(
        newArchiveName: String,
        newPassword: String?,
        compressionLevel: ArchiveCompressionLevel
    ) {
        val session = _archiveSession.value ?: return
        val localFile = session.localArchiveFile ?: return
        viewModelScope.launch {
            _archiveSession.update { it?.copy(isWorking = true) }
            try {
                val cleanName = newArchiveName.trim().ifBlank { "Arsiv" }.let {
                    if (it.lowercase().endsWith(".zip")) it else "$it.zip"
                }
                val targetDir = if (session.isDirectLocalFile) {
                    localFile.parentFile ?: localClient.rootDir
                } else {
                    localClient.rootDir
                }
                val destZip = if (session.isDirectLocalFile && cleanName == localFile.name) {
                    localFile
                } else {
                    localClient.resolveUniqueTarget(targetDir, cleanName)
                }
                val repacked = archiveEngine.repackArchiveToZip(
                    sourceArchive = localFile,
                    destZipFile = destZip,
                    displayName = session.archiveItem.name,
                    sourcePassword = session.password,
                    newPassword = newPassword?.takeIf { it.isNotEmpty() },
                    compressionLevel = compressionLevel
                )
                val updatedInspection = archiveEngine.inspectArchive(repacked, repacked.name)
                val updatedItem = session.archiveItem.copy(
                    name = repacked.name,
                    nativeId = repacked.absolutePath,
                    sourceId = MediaSourceConfig.LOCAL_DEVICE_ID,
                    sourceType = MediaSourceType.LOCAL_DEVICE_STORAGE,
                    sizeBytes = repacked.length()
                )
                _archiveSession.value = session.copy(
                    archiveItem = updatedItem,
                    localArchiveFile = repacked,
                    isDirectLocalFile = true,
                    inspection = updatedInspection,
                    password = newPassword?.takeIf { it.isNotEmpty() },
                    isWorking = false,
                    statusMessage = "Arşiv yeniden paketlendi: ${repacked.name}"
                )
                refresh()
            } catch (e: ArchivePasswordRequiredException) {
                _archiveSession.update {
                    it?.copy(
                        isWorking = false,
                        needsPasswordPrompt = true,
                        statusMessage = e.message ?: "Mevcut arşiv şifresi gerekli."
                    )
                }
            } catch (e: Exception) {
                _archiveSession.update {
                    it?.copy(
                        isWorking = false,
                        statusMessage = e.localizedMessage ?: "Arşiv yeniden paketlenemedi."
                    )
                }
            }
        }
    }

    fun createArchiveFromSelection(
        options: CreateArchiveOptions,
        explicitItems: List<FileManagerItem>? = null
    ) {
        val items = explicitItems ?: getSelectedManagedItems()
        if (items.isEmpty()) return
        val state = _browserState.value
        val destFolderId = state.breadcrumbs.lastOrNull()?.id.orEmpty()

        if (state.activeSourceType != MediaSourceType.LOCAL_DEVICE_STORAGE &&
            options.format == ArchiveFormat.ZIP &&
            options.password.isNullOrEmpty()
        ) {
            compressSelectedToZip(options.archiveName)
            return
        }

        transferJob?.cancel()
        transferJob = viewModelScope.launch {
            _transferProgress.value = FileTransferProgress(
                isRunning = true,
                operationLabel = "${options.format.label} oluşturuluyor",
                completedCount = 0,
                totalCount = items.size,
                currentItemName = options.archiveName
            )
            try {
                val createdName = withContext(Dispatchers.IO) {
                    val targetDir = if (state.activeSourceType == MediaSourceType.LOCAL_DEVICE_STORAGE) {
                        localClient.resolveSafeDir(destFolderId.ifBlank { localClient.rootPath })
                    } else {
                        localClient.rootDir
                    }
                    val stageDir = File(appContext.cacheDir, "arc_build_${System.currentTimeMillis()}").apply { mkdirs() }
                    try {
                        val sourceFiles = items.mapIndexedNotNull { idx, item ->
                            _transferProgress.value = FileTransferProgress(
                                isRunning = true,
                                operationLabel = "${options.format.label} oluşturuluyor",
                                completedCount = idx,
                                totalCount = items.size,
                                currentItemName = item.name
                            )
                            if (item.sourceType == MediaSourceType.LOCAL_DEVICE_STORAGE) {
                                localClient.resolveSafeDir(item.nativeId)
                            } else if (!item.isDirectory) {
                                val bytes = fileTransferEngine.readItemBytes(item)
                                File(stageDir, item.name).also { it.writeBytes(bytes) }
                            } else {
                                null
                            }
                        }
                        if (sourceFiles.isEmpty()) {
                            throw IOException("Arşivlenecek dosya bulunamadı.")
                        }
                        val base = options.archiveName.trim().ifBlank { "Arsiv" }
                        val ext = if (options.format == ArchiveFormat.TAR_GZ) ".tar.gz" else ".zip"
                        val finalName = if (base.lowercase().endsWith(ext)) base else "$base$ext"
                        val destFile = localClient.resolveUniqueTarget(targetDir, finalName)
                        if (options.format == ArchiveFormat.TAR_GZ) {
                            archiveEngine.createTarGzArchive(sourceFiles, destFile)
                        } else {
                            archiveEngine.createZipArchive(
                                sources = sourceFiles,
                                destZipFile = destFile,
                                password = options.password?.takeIf { it.isNotEmpty() },
                                compressionLevel = options.compressionLevel
                            )
                        }
                        destFile.name
                    } finally {
                        stageDir.deleteRecursively()
                    }
                }
                clearSelection()
                _transferProgress.value = FileTransferProgress()
                showMessage("Arşiv oluşturuldu: $createdName")
                refresh()
            } catch (e: Exception) {
                _transferProgress.value = FileTransferProgress()
                showMessage(e.localizedMessage ?: "Arşiv oluşturulamadı.")
            }
        }
    }

    private suspend fun syncModifiedArchiveBackToSource(
        session: ArchiveViewerSessionState,
        localFile: File
    ) {
        if (session.isDirectLocalFile) return
        val item = session.archiveItem
        if (item.sourceType == MediaSourceType.USB_STORAGE || item.sourceType == MediaSourceType.INTERNAL_STORAGE) {
            usbClient.writeDocumentBytes(item.nativeId, localFile.readBytes())
        }
    }

    // ============================================================================================
    // IN-APP FOLDER & MULTI-FILE PICKER (ZERO ANDROID SYSTEM FILE PICKER)
    // ============================================================================================

    private fun openInAppPicker(
        mode: InAppPickerMode,
        title: String,
        confirmLabel: String,
        action: InAppPickerAction
    ) {
        val rootPath = localClient.rootPath
        loadInAppPickerDir(
            mode = mode,
            title = title,
            confirmLabel = confirmLabel,
            rootPath = rootPath,
            rootLabel = "Dahili Depolama",
            dirPath = rootPath,
            safSourceId = null,
            safBreadcrumbs = emptyList(),
            selected = emptySet(),
            action = action
        )
    }

    private fun loadInAppPickerDir(
        mode: InAppPickerMode,
        title: String,
        confirmLabel: String,
        rootPath: String,
        rootLabel: String,
        dirPath: String,
        safSourceId: String?,
        safBreadcrumbs: List<Pair<String, String>>,
        selected: Set<String>,
        action: InAppPickerAction
    ) {
        _inAppPickerState.value = InAppFolderPickerState(
            mode = mode,
            title = title,
            confirmLabel = confirmLabel,
            currentDirPath = dirPath,
            rootPath = rootPath,
            rootLabel = rootLabel,
            safSourceId = safSourceId,
            safBreadcrumbs = safBreadcrumbs,
            selectedFilePaths = selected,
            isLoading = true,
            action = action
        )
        viewModelScope.launch(Dispatchers.IO) {
            if (safSourceId != null) {
                val src = findAllExternalSources().firstOrNull { it.id == safSourceId }
                if (src == null) {
                    withContext(Dispatchers.Main) {
                        showMessage("USB kaynağı bulunamadı.")
                        _inAppPickerState.update { it?.copy(isLoading = false) }
                    }
                    return@launch
                }
                val listing = runCatching {
                    usbClient.listDirectory(src, dirPath, SortOrder.NAME_ASC)
                }.getOrNull()
                val dirs = listing?.folders.orEmpty()
                    .filter { !it.isEncryptedVault }
                    .map { InAppPickerEntry(pathOrUri = it.id, name = it.name, isDirectory = true) }
                val files = if (mode == InAppPickerMode.PICK_FILES_MULTI && listing != null) {
                    buildList {
                        listing.videos.forEach {
                            add(InAppPickerEntry(it.nativeId ?: it.customStreamUrl.orEmpty(), it.name, false, it.sizeBytes, it.mimeType))
                        }
                        listing.images.forEach {
                            add(InAppPickerEntry(it.nativeId ?: it.customMediaUrl.orEmpty(), it.name, false, it.sizeBytes, it.mimeType))
                        }
                        listing.documents.forEach {
                            add(InAppPickerEntry(it.remotePathOrUrl.orEmpty().ifBlank { it.id }, it.name, false, it.sizeBytes, it.mimeType))
                        }
                    }.sortedBy { it.name.lowercase() }
                } else {
                    emptyList()
                }
                withContext(Dispatchers.Main) {
                    _inAppPickerState.value = InAppFolderPickerState(
                        mode = mode,
                        title = title,
                        confirmLabel = confirmLabel,
                        currentDirPath = dirPath,
                        rootPath = rootPath,
                        rootLabel = rootLabel,
                        safSourceId = safSourceId,
                        safBreadcrumbs = safBreadcrumbs.ifEmpty { listOf(rootPath to rootLabel) },
                        directories = dirs,
                        files = files,
                        selectedFilePaths = selected,
                        isLoading = false,
                        action = action
                    )
                }
            } else {
                val dir = runCatching { localClient.resolveSafeDir(dirPath) }.getOrElse { localClient.rootDir }
                val children = dir.listFiles().orEmpty()
                    .filter { showHiddenFiles.value || !it.name.startsWith(".") }
                val dirs = children
                    .filter { it.isDirectory && !vaultEngine.isLocalVaultDirectory(it) }
                    .sortedBy { it.name.lowercase() }
                    .map { InAppPickerEntry(pathOrUri = it.absolutePath, name = it.name, isDirectory = true) }
                val files = if (mode == InAppPickerMode.PICK_FILES_MULTI) {
                    children.filter { it.isFile }
                        .sortedBy { it.name.lowercase() }
                        .map {
                            InAppPickerEntry(
                                pathOrUri = it.absolutePath,
                                name = it.name,
                                isDirectory = false,
                                sizeBytes = it.length(),
                                mimeType = MediaFileClassifier.guessMimeType(it.name, "application/octet-stream")
                            )
                        }
                } else {
                    emptyList()
                }
                withContext(Dispatchers.Main) {
                    _inAppPickerState.value = InAppFolderPickerState(
                        mode = mode,
                        title = title,
                        confirmLabel = confirmLabel,
                        currentDirPath = dir.absolutePath,
                        rootPath = rootPath,
                        rootLabel = rootLabel,
                        safSourceId = null,
                        safBreadcrumbs = emptyList(),
                        directories = dirs,
                        files = files,
                        selectedFilePaths = selected,
                        isLoading = false,
                        action = action
                    )
                }
            }
        }
    }

    fun navigateInAppPicker(dirPath: String, displayName: String? = null) {
        val cur = _inAppPickerState.value ?: return
        val nextCrumbs = if (cur.safSourceId != null) {
            cur.safBreadcrumbs + (dirPath to (displayName ?: "Klasör"))
        } else {
            emptyList()
        }
        loadInAppPickerDir(
            mode = cur.mode,
            title = cur.title,
            confirmLabel = cur.confirmLabel,
            rootPath = cur.rootPath,
            rootLabel = cur.rootLabel,
            dirPath = dirPath,
            safSourceId = cur.safSourceId,
            safBreadcrumbs = nextCrumbs,
            selected = cur.selectedFilePaths,
            action = cur.action
        )
    }

    fun navigateUpInAppPicker() {
        val cur = _inAppPickerState.value ?: return
        if (cur.safSourceId != null) {
            if (cur.safBreadcrumbs.size <= 1) return
            val trimmed = cur.safBreadcrumbs.dropLast(1)
            val parent = trimmed.last()
            loadInAppPickerDir(
                mode = cur.mode,
                title = cur.title,
                confirmLabel = cur.confirmLabel,
                rootPath = cur.rootPath,
                rootLabel = cur.rootLabel,
                dirPath = parent.first,
                safSourceId = cur.safSourceId,
                safBreadcrumbs = trimmed,
                selected = cur.selectedFilePaths,
                action = cur.action
            )
        } else {
            val parent = File(cur.currentDirPath).parentFile ?: return
            navigateInAppPicker(parent.absolutePath)
        }
    }

    fun switchInAppPickerVolume(rootPath: String, label: String, safSourceId: String? = null) {
        val cur = _inAppPickerState.value ?: return
        loadInAppPickerDir(
            mode = cur.mode,
            title = cur.title,
            confirmLabel = cur.confirmLabel,
            rootPath = rootPath,
            rootLabel = label,
            dirPath = rootPath,
            safSourceId = safSourceId,
            safBreadcrumbs = if (safSourceId != null) listOf(rootPath to label) else emptyList(),
            selected = emptySet(),
            action = cur.action
        )
    }

    fun createFolderInAppPicker(folderName: String) {
        val cur = _inAppPickerState.value ?: return
        viewModelScope.launch {
            if (cur.safSourceId != null) {
                val src = findAllExternalSources().firstOrNull { it.id == cur.safSourceId }
                if (src == null) {
                    showMessage("USB kaynağı bulunamadı.")
                    return@launch
                }
                runCatching {
                    usbClient.createFolderReturningUri(src, cur.currentDirPath, folderName)
                }.onSuccess { createdUri ->
                    navigateInAppPicker(createdUri, folderName)
                }.onFailure { err ->
                    showMessage(err.localizedMessage ?: "Klasör oluşturulamadı.")
                }
            } else {
                runCatching {
                    localClient.createFolder(cur.currentDirPath, folderName)
                }.onSuccess { created ->
                    navigateInAppPicker(created.absolutePath)
                }.onFailure { err ->
                    showMessage(err.localizedMessage ?: "Klasör oluşturulamadı.")
                }
            }
        }
    }

    fun toggleInAppPickerFile(filePath: String) {
        _inAppPickerState.update { cur ->
            cur ?: return@update null
            val next = if (filePath in cur.selectedFilePaths) {
                cur.selectedFilePaths - filePath
            } else {
                cur.selectedFilePaths + filePath
            }
            cur.copy(selectedFilePaths = next)
        }
    }

    fun dismissInAppPicker() {
        _inAppPickerState.value = null
    }

    fun confirmInAppPicker() {
        val cur = _inAppPickerState.value ?: return
        _inAppPickerState.value = null
        when (val action = cur.action) {
            is InAppPickerAction.DecryptVaultEntriesToFolder -> {
                val session = _vaultSession.value ?: return
                viewModelScope.launch {
                    _vaultSession.update { it?.copy(isLoading = true) }
                    try {
                        var restored = 0
                        val targetNameLabel: String
                        if (cur.safSourceId != null) {
                            val src = findAllExternalSources().firstOrNull { it.id == cur.safSourceId }
                                ?: throw IOException("USB kaynağı bulunamadı.")
                            targetNameLabel = cur.safBreadcrumbs.lastOrNull()?.second ?: cur.rootLabel
                            withContext(Dispatchers.IO) {
                                action.entries.forEach { entry ->
                                    val baos = java.io.ByteArrayOutputStream()
                                    vaultEngine.decryptEntryToStream(session.location, entry.entryId, baos)
                                    usbClient.createDocument(
                                        source = src,
                                        parentUriString = cur.currentDirPath,
                                        fileName = entry.originalName,
                                        mimeType = entry.mimeType,
                                        bytes = baos.toByteArray()
                                    )
                                    if (action.removeFromVault) {
                                        vaultEngine.deleteEntry(session.location, entry.entryId)
                                    }
                                    restored++
                                }
                            }
                        } else {
                            val targetDir = localClient.resolveSafeDir(cur.currentDirPath)
                            targetNameLabel = targetDir.name.ifBlank { cur.rootLabel }
                            withContext(Dispatchers.IO) {
                                action.entries.forEach { entry ->
                                    val dest = localClient.resolveUniqueTarget(targetDir, entry.originalName)
                                    vaultEngine.decryptEntryToFile(session.location, entry, dest)
                                    if (action.removeFromVault) {
                                        vaultEngine.deleteEntry(session.location, entry.entryId)
                                    }
                                    restored++
                                }
                            }
                        }
                        val refreshed = vaultEngine.openAlreadyUnlockedVaultSnapshot(session.location)
                        if (refreshed != null) {
                            _vaultSession.value = UnlockedVaultSession(
                                location = session.location,
                                manifest = refreshed.manifest,
                                entries = refreshed.entries,
                                folders = refreshed.folders,
                                currentSubpath = session.currentSubpath,
                                isLoading = false,
                                statusMessage = "$restored dosya '$targetNameLabel' klasörüne çıkarıldı"
                            )
                        }
                        refresh()
                    } catch (e: Exception) {
                        _vaultSession.update {
                            it?.copy(
                                isLoading = false,
                                statusMessage = e.localizedMessage ?: "Dosyalar çıkarılamadı."
                            )
                        }
                    }
                }
            }
            is InAppPickerAction.ExtractArchiveToFolder -> {
                val targetDir = runCatching { localClient.resolveSafeDir(cur.currentDirPath) }
                    .getOrElse { localClient.rootDir }
                extractActiveArchiveToDirectory(targetDir, action.selectedEntryPaths, action.createSubfolder)
            }
            is InAppPickerAction.AddFilesToVault -> {
                val items = if (cur.safSourceId != null) {
                    val src = findAllExternalSources().firstOrNull { it.id == cur.safSourceId }
                    if (src == null) emptyList()
                    else {
                        cur.files.filter { it.pathOrUri in cur.selectedFilePaths }.map { entry ->
                            FileManagerItem(
                                key = "pick_saf:${entry.pathOrUri}",
                                nativeId = entry.pathOrUri,
                                name = entry.name,
                                kind = ManagedItemKind.DOCUMENT,
                                sizeBytes = entry.sizeBytes,
                                modifiedTime = null,
                                mimeType = entry.mimeType.ifBlank {
                                    MediaFileClassifier.guessMimeType(entry.name, "application/octet-stream")
                                },
                                sourceId = src.id,
                                sourceType = src.type,
                                parentFolderId = cur.currentDirPath
                            )
                        }
                    }
                } else {
                    cur.selectedFilePaths.mapNotNull { path ->
                        val f = File(path)
                        if (!f.isFile) return@mapNotNull null
                        val mime = MediaFileClassifier.guessMimeType(f.name, "application/octet-stream")
                        FileManagerItem(
                            key = "pick:$path",
                            nativeId = f.absolutePath,
                            name = f.name,
                            kind = ManagedItemKind.DOCUMENT,
                            sizeBytes = f.length(),
                            modifiedTime = null,
                            mimeType = mime,
                            sourceId = MediaSourceConfig.LOCAL_DEVICE_ID,
                            sourceType = MediaSourceType.LOCAL_DEVICE_STORAGE,
                            parentFolderId = f.parentFile?.absolutePath
                        )
                    }
                }
                if (items.isNotEmpty()) {
                    // Explicitly ask user whether to delete or keep original files
                    _pendingVaultEncryptConfirm.value = PendingVaultEncryptionConfirmState(
                        location = action.vaultLocation,
                        items = items,
                        targetSubpath = action.targetSubpath
                    )
                }
            }
            InAppPickerAction.AddFilesToActiveArchive -> {
                val session = _archiveSession.value ?: return
                val localZip = session.localArchiveFile ?: return
                val filesToAdd = cur.selectedFilePaths.map { File(it) }.filter { it.exists() }
                if (filesToAdd.isEmpty()) return
                viewModelScope.launch {
                    _archiveSession.update { it?.copy(isWorking = true) }
                    try {
                        archiveEngine.addFilesToZip(
                            zipFile = localZip,
                            filesToAdd = filesToAdd,
                            targetDirInZip = session.currentSubpath,
                            password = session.password
                        )
                        syncModifiedArchiveBackToSource(session, localZip)
                        val updated = archiveEngine.inspectArchive(localZip, session.archiveItem.name)
                        _archiveSession.update {
                            it?.copy(
                                inspection = updated,
                                isWorking = false,
                                statusMessage = "${filesToAdd.size} dosya arşive eklendi"
                            )
                        }
                        refresh()
                    } catch (e: Exception) {
                        _archiveSession.update {
                            it?.copy(
                                isWorking = false,
                                statusMessage = e.localizedMessage ?: "Dosyalar arşive eklenemedi."
                            )
                        }
                    }
                }
            }
        }
    }

    private fun openTempPreviewFile(tempFile: File, displayName: String, mimeType: String) {
        val fileUri = Uri.fromFile(tempFile).toString()
        when {
            MediaFileClassifier.isVideo(displayName, mimeType) -> {
                val video = DriveVideo(
                    id = MediaFileClassifier.safeStableId("tmpv", tempFile.absolutePath),
                    name = displayName,
                    mimeType = MediaFileClassifier.guessMimeType(displayName, "video/mp4"),
                    sizeBytes = tempFile.length(),
                    modifiedTime = null,
                    driveThumbnailLink = null,
                    hasDriveThumbnail = false,
                    width = null,
                    height = null,
                    durationMillis = null,
                    fileExtension = MediaFileClassifier.extensionOf(displayName).ifBlank { null },
                    customStreamUrl = fileUri,
                    sourceId = MediaSourceConfig.LOCAL_DEVICE_ID,
                    nativeId = tempFile.absolutePath
                )
                _playerSession.value = PlayerSessionState(queue = listOf(video), currentIndex = 0)
            }
            MediaFileClassifier.isImage(displayName, mimeType) -> {
                val image = DriveImage(
                    id = MediaFileClassifier.safeStableId("tmpi", tempFile.absolutePath),
                    name = displayName,
                    mimeType = MediaFileClassifier.guessMimeType(displayName, "image/jpeg"),
                    sizeBytes = tempFile.length(),
                    modifiedTime = null,
                    driveThumbnailLink = null,
                    hasDriveThumbnail = false,
                    width = null,
                    height = null,
                    fileExtension = MediaFileClassifier.extensionOf(displayName).ifBlank { null },
                    customMediaUrl = fileUri,
                    sourceId = MediaSourceConfig.LOCAL_DEVICE_ID,
                    nativeId = tempFile.absolutePath
                )
                _imageSession.value = ImageViewerSessionState(images = listOf(image), currentIndex = 0)
            }
            else -> {
                val resolvedMime = if (mimeType.isBlank() || mimeType.equals("application/octet-stream", ignoreCase = true)) {
                    MediaFileClassifier.guessMimeType(displayName, "application/octet-stream")
                } else {
                    mimeType
                }
                val doc = DriveDocument(
                    id = tempFile.absolutePath,
                    name = displayName,
                    mimeType = resolvedMime,
                    sizeBytes = tempFile.length(),
                    modifiedTime = null,
                    fileExtension = MediaFileClassifier.extensionOf(displayName).ifBlank { null },
                    kind = MediaFileClassifier.classifyDocumentKind(displayName, resolvedMime),
                    sourceId = MediaSourceConfig.TEMP_PREVIEW_ID,
                    remotePathOrUrl = tempFile.absolutePath,
                    isReadOnlySource = true
                )
                _documentSession.value = DocumentEditorSessionState(document = doc, isLoading = true)
                loadDocumentSessionBytes(doc)
            }
        }
    }

    private fun cleanupTempPreviewDir(folderName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { File(appContext.cacheDir, folderName).deleteRecursively() }
        }
    }

    override fun onCleared() {
        super.onCleared()
        cancelAllThumbnailJobs()
        vaultBackgroundDecryptJob?.cancel()
        activeVaultThumbJobs.values.forEach { it.cancel() }
        activeVaultThumbJobs.clear()
        runCatching { File(appContext.cacheDir, "vault_preview").deleteRecursively() }
        runCatching { File(appContext.cacheDir, "vault_thumbs").deleteRecursively() }
        vaultEngine.lockAllVaults()
        DirectUsbMediaRegistry.clearAll()
        localVideoProxy.stop()
    }
}
