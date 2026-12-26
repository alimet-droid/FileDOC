package com.example.data.cache

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.model.AppAppearanceSettings
import com.example.data.model.AppLanguage
import com.example.data.model.AppThemePreset
import com.example.data.model.FavoriteFolderBookmark
import com.example.data.model.FavoriteFolderBookmarkList
import com.example.data.model.MediaSourceConfig
import com.example.data.model.MediaSourceConfigList
import com.example.data.model.SortOrder
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

data class SlideshowPlan(
    val intervalSeconds: Int = 5,
    val shuffle: Boolean = false,
    val loop: Boolean = true,
    val smoothMotion: Boolean = true
)

private val Context.driveCineDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "drivecine_prefs"
)

class PlaybackPrefsStore(
    private val context: Context
) {
    private val moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()
    private val sourcesAdapter = moshi.adapter(MediaSourceConfigList::class.java)
    private val bookmarksAdapter = moshi.adapter(FavoriteFolderBookmarkList::class.java)

    private val keyIsGridView = booleanPreferencesKey("is_grid_view")
    private val keyGridColumns = intPreferencesKey("grid_columns")
    private val keySortOrder = stringPreferencesKey("sort_order")
    private val keyUseExternalPlayer = booleanPreferencesKey("use_external_player")
    private val keySlideshowInterval = intPreferencesKey("slideshow_interval_sec")
    private val keySlideshowShuffle = booleanPreferencesKey("slideshow_shuffle")
    private val keySlideshowLoop = booleanPreferencesKey("slideshow_loop")
    private val keySlideshowMotion = booleanPreferencesKey("slideshow_motion")
    private val keySavedSourcesJson = stringPreferencesKey("saved_media_sources_json")
    private val keyShowHiddenFiles = booleanPreferencesKey("show_hidden_files")
    private val keyFavoriteBookmarksJson = stringPreferencesKey("favorite_bookmarks_json")
    private val keyVaultGalleryView = booleanPreferencesKey("vault_gallery_view")
    private val keyVaultGridColumns = intPreferencesKey("vault_grid_columns")
    private val keyPlayerVolume = floatPreferencesKey("player_volume")
    private val keyVideoThumbCaptureSeconds = intPreferencesKey("video_thumb_capture_seconds")
    private val keyAppTheme = stringPreferencesKey("app_theme_preset")
    private val keyAppLanguage = stringPreferencesKey("app_language_code")
    private val keyFontScale = floatPreferencesKey("app_font_scale")
    private val keyCompactMode = booleanPreferencesKey("app_compact_mode")
    private val keyConfirmBeforeDelete = booleanPreferencesKey("app_confirm_before_delete")
    private val keyShowFileDetails = booleanPreferencesKey("app_show_file_details")
    private val keyAutoResumePlayback = booleanPreferencesKey("app_auto_resume_playback")
    private val keyKeepScreenOn = booleanPreferencesKey("app_keep_screen_on")
    private val keyAutoFullscreenFolders = booleanPreferencesKey("app_auto_fullscreen_folders")

    val appSettingsFlow: Flow<AppAppearanceSettings> = context.driveCineDataStore.data.map { prefs ->
        AppAppearanceSettings(
            theme = AppThemePreset.fromStored(prefs[keyAppTheme]),
            language = AppLanguage.fromStored(prefs[keyAppLanguage]),
            fontScale = (prefs[keyFontScale] ?: AppAppearanceSettings.DEFAULT_FONT_SCALE)
                .coerceIn(AppAppearanceSettings.MIN_FONT_SCALE, AppAppearanceSettings.MAX_FONT_SCALE),
            compactMode = prefs[keyCompactMode] ?: false,
            confirmBeforeDelete = prefs[keyConfirmBeforeDelete] ?: true,
            showFileDetails = prefs[keyShowFileDetails] ?: true,
            autoResumePlayback = prefs[keyAutoResumePlayback] ?: true,
            keepScreenOn = prefs[keyKeepScreenOn] ?: false,
            autoFullscreenFolders = prefs[keyAutoFullscreenFolders] ?: true
        )
    }

    val showHiddenFilesFlow: Flow<Boolean> = context.driveCineDataStore.data.map { prefs ->
        prefs[keyShowHiddenFiles] ?: false
    }

    val isGridViewFlow: Flow<Boolean> = context.driveCineDataStore.data.map { prefs ->
        prefs[keyIsGridView] ?: true
    }

    // Default to 3 items side-by-side; user-adjustable between 2 and 5 columns
    val gridColumnsFlow: Flow<Int> = context.driveCineDataStore.data.map { prefs ->
        (prefs[keyGridColumns] ?: DEFAULT_GRID_COLUMNS).coerceIn(MIN_GRID_COLUMNS, MAX_GRID_COLUMNS)
    }

    val vaultGalleryViewFlow: Flow<Boolean> = context.driveCineDataStore.data.map { prefs ->
        prefs[keyVaultGalleryView] ?: true
    }

    val vaultGridColumnsFlow: Flow<Int> = context.driveCineDataStore.data.map { prefs ->
        (prefs[keyVaultGridColumns] ?: 3).coerceIn(2, 4)
    }

    val useExternalPlayerFlow: Flow<Boolean> = context.driveCineDataStore.data.map { prefs ->
        prefs[keyUseExternalPlayer] ?: false
    }

    val playerVolumeFlow: Flow<Float> = context.driveCineDataStore.data.map { prefs ->
        (prefs[keyPlayerVolume] ?: DEFAULT_PLAYER_VOLUME).coerceIn(0f, 1f)
    }

    val videoThumbnailSecondsFlow: Flow<Int> = context.driveCineDataStore.data.map { prefs ->
        (prefs[keyVideoThumbCaptureSeconds] ?: DEFAULT_THUMB_CAPTURE_SECONDS)
            .coerceIn(0, MAX_THUMB_CAPTURE_SECONDS)
    }

    val slideshowPlanFlow: Flow<SlideshowPlan> = context.driveCineDataStore.data.map { prefs ->
        SlideshowPlan(
            intervalSeconds = (prefs[keySlideshowInterval] ?: 5).coerceIn(2, 30),
            shuffle = prefs[keySlideshowShuffle] ?: false,
            loop = prefs[keySlideshowLoop] ?: true,
            smoothMotion = prefs[keySlideshowMotion] ?: true
        )
    }

    val sortOrderFlow: Flow<SortOrder> = context.driveCineDataStore.data.map { prefs ->
        val raw = prefs[keySortOrder]
        SortOrder.entries.firstOrNull { it.name == raw } ?: SortOrder.MODIFIED_DESC
    }

    val savedSourcesFlow: Flow<List<MediaSourceConfig>> = context.driveCineDataStore.data.map { prefs ->
        val raw = prefs[keySavedSourcesJson].orEmpty()
        if (raw.isBlank()) {
            emptyList()
        } else {
            runCatching { sourcesAdapter.fromJson(raw)?.sources.orEmpty() }
                .getOrDefault(emptyList())
        }
    }

    val favoriteBookmarksFlow: Flow<List<FavoriteFolderBookmark>> = context.driveCineDataStore.data.map { prefs ->
        val raw = prefs[keyFavoriteBookmarksJson].orEmpty()
        if (raw.isBlank()) {
            emptyList()
        } else {
            runCatching { bookmarksAdapter.fromJson(raw)?.bookmarks.orEmpty() }
                .getOrDefault(emptyList())
        }
    }

    val playbackPositionsFlow: Flow<Map<String, Long>> = context.driveCineDataStore.data.map { prefs ->
        buildMap {
            prefs.asMap().forEach { (key, value) ->
                if (key.name.startsWith(POSITION_PREFIX) && value is Long && value > 0L) {
                    put(key.name.removePrefix(POSITION_PREFIX), value)
                }
            }
        }
    }

    suspend fun setGridView(isGrid: Boolean) {
        context.driveCineDataStore.edit { prefs ->
            prefs[keyIsGridView] = isGrid
        }
    }

    suspend fun setGridColumns(columns: Int) {
        context.driveCineDataStore.edit { prefs ->
            prefs[keyGridColumns] = columns.coerceIn(MIN_GRID_COLUMNS, MAX_GRID_COLUMNS)
        }
    }

    suspend fun setVaultGalleryView(isGallery: Boolean) {
        context.driveCineDataStore.edit { prefs ->
            prefs[keyVaultGalleryView] = isGallery
        }
    }

    suspend fun setVaultGridColumns(columns: Int) {
        context.driveCineDataStore.edit { prefs ->
            prefs[keyVaultGridColumns] = columns.coerceIn(2, 4)
        }
    }

    suspend fun setUseExternalPlayer(useExternal: Boolean) {
        context.driveCineDataStore.edit { prefs ->
            prefs[keyUseExternalPlayer] = useExternal
        }
    }

    suspend fun setPlayerVolume(volume: Float) {
        context.driveCineDataStore.edit { prefs ->
            prefs[keyPlayerVolume] = volume.coerceIn(0f, 1f)
        }
    }

    suspend fun setVideoThumbnailSeconds(seconds: Int) {
        context.driveCineDataStore.edit { prefs ->
            prefs[keyVideoThumbCaptureSeconds] = seconds.coerceIn(0, MAX_THUMB_CAPTURE_SECONDS)
        }
    }

    suspend fun setSlideshowPlan(plan: SlideshowPlan) {
        context.driveCineDataStore.edit { prefs ->
            prefs[keySlideshowInterval] = plan.intervalSeconds.coerceIn(2, 30)
            prefs[keySlideshowShuffle] = plan.shuffle
            prefs[keySlideshowLoop] = plan.loop
            prefs[keySlideshowMotion] = plan.smoothMotion
        }
    }

    suspend fun setShowHiddenFiles(showHidden: Boolean) {
        context.driveCineDataStore.edit { prefs ->
            prefs[keyShowHiddenFiles] = showHidden
        }
    }

    suspend fun setSortOrder(order: SortOrder) {
        context.driveCineDataStore.edit { prefs ->
            prefs[keySortOrder] = order.name
        }
    }

    suspend fun saveMediaSources(sources: List<MediaSourceConfig>) {
        val json = runCatching { sourcesAdapter.toJson(MediaSourceConfigList(sources)) }.getOrNull() ?: return
        context.driveCineDataStore.edit { prefs ->
            prefs[keySavedSourcesJson] = json
        }
    }

    suspend fun saveFavoriteBookmarks(bookmarks: List<FavoriteFolderBookmark>) {
        val json = runCatching {
            bookmarksAdapter.toJson(FavoriteFolderBookmarkList(bookmarks))
        }.getOrNull() ?: return
        context.driveCineDataStore.edit { prefs ->
            prefs[keyFavoriteBookmarksJson] = json
        }
    }

    suspend fun setAppTheme(theme: AppThemePreset) {
        context.driveCineDataStore.edit { prefs ->
            prefs[keyAppTheme] = theme.name
        }
    }

    suspend fun setAppLanguage(language: AppLanguage) {
        context.driveCineDataStore.edit { prefs ->
            prefs[keyAppLanguage] = language.code
        }
    }

    suspend fun setFontScale(scale: Float) {
        context.driveCineDataStore.edit { prefs ->
            prefs[keyFontScale] = scale.coerceIn(
                AppAppearanceSettings.MIN_FONT_SCALE,
                AppAppearanceSettings.MAX_FONT_SCALE
            )
        }
    }

    suspend fun setCompactMode(enabled: Boolean) {
        context.driveCineDataStore.edit { prefs ->
            prefs[keyCompactMode] = enabled
        }
    }

    suspend fun setConfirmBeforeDelete(enabled: Boolean) {
        context.driveCineDataStore.edit { prefs ->
            prefs[keyConfirmBeforeDelete] = enabled
        }
    }

    suspend fun setShowFileDetails(enabled: Boolean) {
        context.driveCineDataStore.edit { prefs ->
            prefs[keyShowFileDetails] = enabled
        }
    }

    suspend fun setAutoResumePlayback(enabled: Boolean) {
        context.driveCineDataStore.edit { prefs ->
            prefs[keyAutoResumePlayback] = enabled
        }
    }

    suspend fun setKeepScreenOn(enabled: Boolean) {
        context.driveCineDataStore.edit { prefs ->
            prefs[keyKeepScreenOn] = enabled
        }
    }

    suspend fun setAutoFullscreenFolders(enabled: Boolean) {
        context.driveCineDataStore.edit { prefs ->
            prefs[keyAutoFullscreenFolders] = enabled
        }
    }

    suspend fun resetAppSettings() {
        context.driveCineDataStore.edit { prefs ->
            prefs[keyAppTheme] = AppThemePreset.MIDNIGHT_AMBER.name
            prefs[keyAppLanguage] = AppLanguage.TR.code
            prefs[keyFontScale] = AppAppearanceSettings.DEFAULT_FONT_SCALE
            prefs[keyCompactMode] = false
            prefs[keyConfirmBeforeDelete] = true
            prefs[keyShowFileDetails] = true
            prefs[keyAutoResumePlayback] = true
            prefs[keyKeepScreenOn] = false
            prefs[keyAutoFullscreenFolders] = true
            prefs[keyIsGridView] = true
            prefs[keyGridColumns] = DEFAULT_GRID_COLUMNS
            prefs[keyShowHiddenFiles] = false
            prefs[keyUseExternalPlayer] = false
            prefs[keyVideoThumbCaptureSeconds] = DEFAULT_THUMB_CAPTURE_SECONDS
        }
    }

    suspend fun savePlaybackPosition(fileId: String, positionMs: Long, durationMs: Long) {
        if (!SAFE_ID_REGEX.matches(fileId)) return
        val key = longPreferencesKey("$POSITION_PREFIX$fileId")
        context.driveCineDataStore.edit { prefs ->
            val finished = durationMs > 0L && positionMs >= (durationMs * 0.95).toLong()
            if (positionMs < 3_000L || finished) {
                prefs.remove(key)
            } else {
                prefs[key] = positionMs
            }
        }
    }

    companion object {
        const val DEFAULT_GRID_COLUMNS = 3
        const val MIN_GRID_COLUMNS = 2
        const val MAX_GRID_COLUMNS = 5
        const val DEFAULT_PLAYER_VOLUME = 1.0f
        const val DEFAULT_THUMB_CAPTURE_SECONDS = 0
        const val MAX_THUMB_CAPTURE_SECONDS = 3600
        private const val POSITION_PREFIX = "pos_"
        private val SAFE_ID_REGEX = Regex("^[a-zA-Z0-9_-]{4,128}$")
    }
}
