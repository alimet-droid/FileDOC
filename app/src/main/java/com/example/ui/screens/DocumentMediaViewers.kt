package com.example.ui.screens

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.TextDecrease
import androidx.compose.material.icons.rounded.TextIncrease
import androidx.compose.material.icons.rounded.ViewAgenda
import androidx.compose.material.icons.rounded.ViewCarousel
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ZoomOut
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.example.R
import com.example.data.model.DriveDocument
import com.example.ui.theme.CinemaAmber
import com.example.ui.theme.CinemaAmberContainer
import com.example.ui.theme.CloudCyan
import com.example.ui.theme.ObsidianBase
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.ObsidianSurfaceElevated
import com.example.ui.theme.ObsidianSurfaceHighest
import com.example.ui.util.FormatUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

private val INVERT_COLOR_FILTER = ColorFilter.colorMatrix(
    ColorMatrix(
        floatArrayOf(
            -1f, 0f, 0f, 0f, 255f,
            0f, -1f, 0f, 0f, 255f,
            0f, 0f, -1f, 0f, 255f,
            0f, 0f, 0f, 1f, 0f
        )
    )
)

/**
 * Full-featured built-in PDF viewer backed by Android's native PDFium [PdfRenderer].
 * Supports continuous vertical scrolling & single-page mode, pinch/double-tap zoom + pan,
 * dark/night invert reading mode, page jump dialog, and password-protected PDF diagnostics.
 */
@Composable
fun PdfDocumentViewer(
    filePath: String?,
    onOpenExternally: () -> Unit,
    onExport: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val renderMutex = remember(filePath) { Mutex() }

    var pageCount by remember(filePath) { mutableIntStateOf(0) }
    var currentPage by remember(filePath) { mutableIntStateOf(0) }
    var pdfError by remember(filePath) { mutableStateOf<String?>(null) }
    var isContinuousScroll by remember(filePath) { mutableStateOf(true) }
    var isNightInvert by remember(filePath) { mutableStateOf(false) }
    var zoomScale by remember(filePath) { mutableFloatStateOf(1f) }
    var panOffset by remember(filePath) { mutableStateOf(Offset.Zero) }
    var showJumpDialog by remember { mutableStateOf(false) }
    var jumpInput by remember { mutableStateOf("") }

    var rendererPair by remember(filePath) { mutableStateOf<Pair<ParcelFileDescriptor, PdfRenderer>?>(null) }
    var isOpening by remember(filePath) { mutableStateOf(true) }

    // Memory-bounded LRU cache for rendered page bitmaps (~24 MB max)
    val pageBitmapCache = remember(filePath) {
        object : LruCache<Int, Bitmap>(24 * 1024) {
            override fun sizeOf(key: Int, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
        }
    }

    LaunchedEffect(filePath) {
        isOpening = true
        pdfError = null
        pageCount = 0
        currentPage = 0
        pageBitmapCache.evictAll()
        val opened = withContext(Dispatchers.IO) {
            runCatching {
                val file = filePath?.let { File(it) }
                if (file == null || !file.isFile || file.length() == 0L) {
                    throw IllegalStateException("PDF dosyası bulunamadı veya boş.")
                }
                val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                try {
                    val renderer = PdfRenderer(pfd)
                    pfd to renderer
                } catch (t: Throwable) {
                    runCatching { pfd.close() }
                    throw t
                }
            }
        }
        opened.onSuccess { pair ->
            rendererPair = pair
            pageCount = pair.second.pageCount
            isOpening = false
        }.onFailure { err ->
            pdfError = when (err) {
                is SecurityException -> "Bu PDF dosyası kendi parolasıyla şifrelenmiş. Harici PDF okuyucu ile açabilirsiniz."
                else -> err.localizedMessage ?: "PDF dosyası açılamadı."
            }
            rendererPair = null
            isOpening = false
        }
    }

    DisposableEffect(rendererPair) {
        val current = rendererPair
        onDispose {
            pageBitmapCache.evictAll()
            runCatching { current?.second?.close() }
            runCatching { current?.first?.close() }
        }
    }

    suspend fun renderPageBitmap(pageIdx: Int, targetWidth: Int): Bitmap? {
        pageBitmapCache.get(pageIdx)?.let { cached ->
            if (!cached.isRecycled) return cached
        }
        val renderer = rendererPair?.second ?: return null
        return withContext(Dispatchers.IO) {
            renderMutex.withLock {
                pageBitmapCache.get(pageIdx)?.let { cached ->
                    if (!cached.isRecycled) return@withLock cached
                }
                if (pageIdx !in 0 until renderer.pageCount) return@withLock null
                runCatching {
                    renderer.openPage(pageIdx).use { page ->
                        val aspect = page.height.coerceAtLeast(1).toFloat() / page.width.coerceAtLeast(1).toFloat()
                        val w = targetWidth.coerceIn(720, 1800)
                        val h = (w * aspect).toInt().coerceIn(200, 3200)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(android.graphics.Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        pageBitmapCache.put(pageIdx, bmp)
                        bmp
                    }
                }.getOrNull()
            }
        }
    }

    val listState = rememberLazyListState()
    val visibleFirstPage by remember(listState) {
        derivedStateOf { listState.firstVisibleItemIndex }
    }
    LaunchedEffect(visibleFirstPage, isContinuousScroll) {
        if (isContinuousScroll && pageCount > 0) {
            currentPage = visibleFirstPage.coerceIn(0, pageCount - 1)
        }
    }

    fun jumpToPage(target: Int) {
        val clamped = target.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
        currentPage = clamped
        panOffset = Offset.Zero
        if (isContinuousScroll) {
            scope.launch { listState.scrollToItem(clamped) }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (isOpening) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(color = CinemaAmber)
                    Text(
                        text = stringResource(R.string.doc_loading),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            return
        }

        if (pdfError != null || pageCount == 0) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(44.dp)
                    )
                    Text(
                        text = pdfError ?: "PDF sayfası bulunamadı.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = onOpenExternally,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = CinemaAmber,
                                contentColor = ObsidianBase
                            )
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.action_open_external), fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(onClick = onExport) {
                            Text(stringResource(R.string.action_save_as))
                        }
                    }
                }
            }
            return
        }

        // Top reader utility strip: Scroll/Single toggle, Zoom controls, Night invert toggle
        Surface(
            color = ObsidianSurface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = {
                            isContinuousScroll = !isContinuousScroll
                            zoomScale = 1f
                            panOffset = Offset.Zero
                            if (isContinuousScroll) {
                                scope.launch { listState.scrollToItem(currentPage) }
                            }
                        },
                        modifier = Modifier.testTag("pdf_layout_mode_toggle")
                    ) {
                        Icon(
                            imageVector = if (isContinuousScroll) Icons.Rounded.ViewAgenda else Icons.Rounded.ViewCarousel,
                            contentDescription = stringResource(
                                if (isContinuousScroll) R.string.pdf_mode_single_page else R.string.pdf_mode_continuous
                            ),
                            tint = CinemaAmber
                        )
                    }
                    IconButton(
                        onClick = { isNightInvert = !isNightInvert },
                        modifier = Modifier.testTag("pdf_night_mode_toggle")
                    ) {
                        Icon(
                            imageVector = if (isNightInvert) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                            contentDescription = stringResource(R.string.pdf_night_mode_toggle),
                            tint = if (isNightInvert) CloudCyan else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = {
                            zoomScale = (zoomScale - 0.35f).coerceAtLeast(1f)
                            if (zoomScale <= 1.01f) panOffset = Offset.Zero
                        },
                        enabled = zoomScale > 1.01f,
                        modifier = Modifier.testTag("pdf_zoom_out_button")
                    ) {
                        Icon(Icons.Rounded.ZoomOut, contentDescription = stringResource(R.string.pdf_zoom_out))
                    }
                    TextButton(
                        onClick = {
                            zoomScale = 1f
                            panOffset = Offset.Zero
                        },
                        modifier = Modifier.testTag("pdf_zoom_reset_button")
                    ) {
                        Text(
                            text = "${(zoomScale * 100).toInt()}%",
                            style = MaterialTheme.typography.labelMedium,
                            color = CinemaAmber,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    IconButton(
                        onClick = { zoomScale = (zoomScale + 0.35f).coerceAtMost(4f) },
                        enabled = zoomScale < 3.95f,
                        modifier = Modifier.testTag("pdf_zoom_in_button")
                    ) {
                        Icon(Icons.Rounded.ZoomIn, contentDescription = stringResource(R.string.pdf_zoom_in))
                    }
                }
            }
        }

        // Main PDF surface
        if (isContinuousScroll) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Color(0xFF14171D))
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onDoubleTap = {
                                if (zoomScale > 1.1f) {
                                    zoomScale = 1f
                                    panOffset = Offset.Zero
                                } else {
                                    zoomScale = 2f
                                }
                            }
                        )
                    }
            ) {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = zoomScale
                            scaleY = zoomScale
                            translationX = panOffset.x
                        }
                        .testTag("pdf_continuous_list")
                ) {
                    items(count = pageCount, key = { it }) { pageIdx ->
                        var pageBmp by remember(filePath, pageIdx) {
                            mutableStateOf(pageBitmapCache.get(pageIdx)?.takeIf { !it.isRecycled })
                        }
                        LaunchedEffect(filePath, pageIdx) {
                            if (pageBmp == null || pageBmp?.isRecycled == true) {
                                pageBmp = renderPageBitmap(pageIdx, targetWidth = 1280)
                            }
                        }
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = if (isNightInvert) Color(0xFF1A1D24) else Color.White,
                            shadowElevation = 3.dp,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            val bmp = pageBmp
                            if (bmp != null && !bmp.isRecycled) {
                                val ratio = (bmp.width.toFloat() / bmp.height.coerceAtLeast(1).toFloat())
                                    .coerceIn(0.45f, 2.2f)
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = stringResource(R.string.doc_pdf_page_fmt, pageIdx + 1, pageCount),
                                    contentScale = ContentScale.FillWidth,
                                    colorFilter = if (isNightInvert) INVERT_COLOR_FILTER else null,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(ratio)
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(340.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    CircularProgressIndicator(
                                        color = CinemaAmber,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(28.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else {
            // Single-page fit mode with full pinch-to-zoom + pan + double-tap
            var singlePageBmp by remember(filePath, currentPage) {
                mutableStateOf(pageBitmapCache.get(currentPage)?.takeIf { !it.isRecycled })
            }
            LaunchedEffect(filePath, currentPage) {
                singlePageBmp = renderPageBitmap(currentPage, targetWidth = 1520)
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Color(0xFF14171D))
                    .pointerInput(currentPage) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val newScale = (zoomScale * zoom).coerceIn(1f, 4f)
                            zoomScale = newScale
                            panOffset = if (newScale > 1.02f) {
                                val maxX = (size.width * (newScale - 1f)) / 2f
                                val maxY = (size.height * (newScale - 1f)) / 2f
                                Offset(
                                    x = (panOffset.x + pan.x).coerceIn(-maxX, maxX),
                                    y = (panOffset.y + pan.y).coerceIn(-maxY, maxY)
                                )
                            } else {
                                Offset.Zero
                            }
                        }
                    }
                    .pointerInput(currentPage) {
                        detectTapGestures(
                            onDoubleTap = {
                                if (zoomScale > 1.1f) {
                                    zoomScale = 1f
                                    panOffset = Offset.Zero
                                } else {
                                    zoomScale = 2.2f
                                }
                            }
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                val bmp = singlePageBmp
                if (bmp != null && !bmp.isRecycled) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = stringResource(R.string.doc_pdf_page_fmt, currentPage + 1, pageCount),
                        contentScale = ContentScale.Fit,
                        colorFilter = if (isNightInvert) INVERT_COLOR_FILTER else null,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(10.dp)
                            .graphicsLayer {
                                scaleX = zoomScale
                                scaleY = zoomScale
                                translationX = panOffset.x
                                translationY = panOffset.y
                            }
                    )
                } else {
                    CircularProgressIndicator(color = CinemaAmber)
                }
            }
        }

        // Bottom page navigation bar with tap-to-jump page indicator
        Surface(
            color = ObsidianSurface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(
                    onClick = { if (currentPage > 0) jumpToPage(currentPage - 1) },
                    enabled = currentPage > 0,
                    modifier = Modifier.testTag("pdf_prev_page")
                ) {
                    Icon(Icons.Rounded.ChevronLeft, contentDescription = "Önceki sayfa")
                }
                Surface(
                    onClick = {
                        jumpInput = (currentPage + 1).toString()
                        showJumpDialog = true
                    },
                    shape = RoundedCornerShape(10.dp),
                    color = CinemaAmberContainer.copy(alpha = 0.4f),
                    modifier = Modifier.testTag("pdf_page_jump_button")
                ) {
                    Text(
                        text = stringResource(R.string.doc_pdf_page_fmt, currentPage + 1, pageCount),
                        style = MaterialTheme.typography.titleSmall,
                        color = CinemaAmber,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { if (currentPage < pageCount - 1) jumpToPage(currentPage + 1) },
                        enabled = currentPage < pageCount - 1,
                        modifier = Modifier.testTag("pdf_next_page")
                    ) {
                        Icon(Icons.Rounded.ChevronRight, contentDescription = "Sonraki sayfa")
                    }
                    IconButton(onClick = onExport, modifier = Modifier.testTag("pdf_export_button")) {
                        Icon(Icons.Rounded.Download, contentDescription = stringResource(R.string.action_save_as))
                    }
                }
            }
        }
    }

    if (showJumpDialog) {
        AlertDialog(
            onDismissRequest = { showJumpDialog = false },
            containerColor = ObsidianSurfaceElevated,
            title = { Text(stringResource(R.string.pdf_jump_page_title)) },
            text = {
                OutlinedTextField(
                    value = jumpInput,
                    onValueChange = { v -> jumpInput = v.filter { it.isDigit() } },
                    label = { Text("1 - $pageCount") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val p = jumpInput.toIntOrNull()
                        if (p != null && p in 1..pageCount) {
                            jumpToPage(p - 1)
                        }
                        showJumpDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CinemaAmber, contentColor = ObsidianBase)
                ) {
                    Text(stringResource(R.string.pdf_jump_confirm), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showJumpDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

/**
 * Built-in Audio Player powered by Media3 ExoPlayer for MP3, WAV, FLAC, M4A, AAC, OGG, OPUS, AMR
 * across regular storage, USB drives, Archives, and Encrypted Folders.
 */
@Composable
fun AudioDocumentPlayer(
    doc: DriveDocument,
    filePath: String?,
    onOpenExternally: () -> Unit,
    onExport: () -> Unit
) {
    val context = LocalContext.current
    var isPlaying by remember(filePath) { mutableStateOf(false) }
    var currentPositionMs by remember(filePath) { mutableLongStateOf(0L) }
    var durationMs by remember(filePath) { mutableLongStateOf(0L) }
    var playbackSpeed by remember(filePath) { mutableFloatStateOf(1f) }
    var errorMessage by remember(filePath) { mutableStateOf<String?>(null) }

    val exoPlayer = remember(filePath) {
        if (filePath.isNullOrBlank() || !File(filePath).isFile) {
            null
        } else {
            ExoPlayer.Builder(context).build().apply {
                setMediaItem(MediaItem.fromUri(Uri.fromFile(File(filePath))))
                prepare()
                playWhenReady = true
            }
        }
    }

    DisposableEffect(exoPlayer) {
        if (exoPlayer == null) {
            errorMessage = "Ses dosyası yüklenemedi."
            return@DisposableEffect onDispose {}
        }
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    durationMs = exoPlayer.duration.coerceAtLeast(0L)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                errorMessage = error.localizedMessage ?: "Ses dosyası oynatılamadı."
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    LaunchedEffect(exoPlayer) {
        while (exoPlayer != null) {
            currentPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
            if (exoPlayer.duration > 0L) durationMs = exoPlayer.duration
            delay(250L)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = ObsidianSurface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 480.dp)
        ) {
            Column(
                modifier = Modifier.padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = Color(0xFFEC407A).copy(alpha = 0.18f),
                    modifier = Modifier.size(76.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.AudioFile,
                            contentDescription = null,
                            tint = Color(0xFFEC407A),
                            modifier = Modifier.size(40.dp)
                        )
                    }
                }

                Text(
                    text = doc.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                Text(
                    text = "${doc.badgeLabel} • ${FormatUtils.formatFileSize(doc.sizeBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (errorMessage != null) {
                    Text(
                        text = errorMessage!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center
                    )
                    Button(
                        onClick = onOpenExternally,
                        colors = ButtonDefaults.buttonColors(containerColor = CinemaAmber, contentColor = ObsidianBase)
                    ) {
                        Text(stringResource(R.string.action_open_external), fontWeight = FontWeight.Bold)
                    }
                } else {
                    val safeDuration = durationMs.coerceAtLeast(1L)
                    Slider(
                        value = currentPositionMs.toFloat().coerceIn(0f, safeDuration.toFloat()),
                        onValueChange = { pos ->
                            currentPositionMs = pos.toLong()
                            exoPlayer?.seekTo(pos.toLong())
                        },
                        valueRange = 0f..safeDuration.toFloat(),
                        colors = SliderDefaults.colors(
                            thumbColor = CinemaAmber,
                            activeTrackColor = CinemaAmber,
                            inactiveTrackColor = ObsidianSurfaceHighest
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("audio_seek_slider")
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = FormatUtils.formatDuration(currentPositionMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = FormatUtils.formatDuration(durationMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = {
                                exoPlayer?.let { p -> p.seekTo((p.currentPosition - 10_000L).coerceAtLeast(0L)) }
                            },
                            modifier = Modifier.testTag("audio_replay_10")
                        ) {
                            Icon(Icons.Rounded.Replay10, contentDescription = "10 sn geri", modifier = Modifier.size(28.dp))
                        }
                        Surface(
                            onClick = {
                                exoPlayer?.let { p ->
                                    if (p.isPlaying) p.pause() else p.play()
                                }
                            },
                            shape = CircleShape,
                            color = CinemaAmber,
                            modifier = Modifier
                                .size(60.dp)
                                .testTag("audio_play_pause_button")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                    contentDescription = if (isPlaying) "Duraklat" else "Oynat",
                                    tint = ObsidianBase,
                                    modifier = Modifier.size(34.dp)
                                )
                            }
                        }
                        IconButton(
                            onClick = {
                                exoPlayer?.let { p ->
                                    val max = p.duration.coerceAtLeast(0L)
                                    p.seekTo((p.currentPosition + 10_000L).coerceAtMost(max))
                                }
                            },
                            modifier = Modifier.testTag("audio_forward_10")
                        ) {
                            Icon(Icons.Rounded.Forward10, contentDescription = "10 sn ileri", modifier = Modifier.size(28.dp))
                        }
                    }

                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)) { spd ->
                            FilterChip(
                                selected = kotlin.math.abs(playbackSpeed - spd) < 0.01f,
                                onClick = {
                                    playbackSpeed = spd
                                    exoPlayer?.setPlaybackSpeed(spd)
                                },
                                label = { Text("${spd}x") },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = CinemaAmberContainer,
                                    selectedLabelColor = CinemaAmber
                                )
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = onExport,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.action_save_as))
                    }
                }
            }
        }
    }
}

/**
 * Clean, distraction-free built-in reader for Word (.doc), Rich Text (.rtf), OpenDocument (.odt),
 * E-Books (.epub), and rendered HTML pages with font scaling, in-document search, and copyable text.
 */
@Composable
fun RichDocumentReaderView(
    text: String,
    bannerHint: String? = null,
    modifier: Modifier = Modifier
) {
    var fontSizeSp by remember { mutableFloatStateOf(15f) }
    var showSearch by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }

    val matchCount = remember(text, searchQuery) {
        if (searchQuery.isBlank()) 0
        else Regex(Regex.escape(searchQuery), RegexOption.IGNORE_CASE).findAll(text).count()
    }

    Column(modifier = modifier.fillMaxSize()) {
        Surface(color = ObsidianSurface, modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { fontSizeSp = (fontSizeSp - 2f).coerceAtLeast(11f) },
                        modifier = Modifier.testTag("reader_font_decrease")
                    ) {
                        Icon(Icons.Rounded.TextDecrease, contentDescription = "Yazıyı küçült")
                    }
                    Text(
                        text = "${fontSizeSp.toInt()} pt",
                        style = MaterialTheme.typography.labelSmall,
                        color = CinemaAmber
                    )
                    IconButton(
                        onClick = { fontSizeSp = (fontSizeSp + 2f).coerceAtMost(28f) },
                        modifier = Modifier.testTag("reader_font_increase")
                    ) {
                        Icon(Icons.Rounded.TextIncrease, contentDescription = "Yazıyı büyüt")
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val words = remember(text) {
                        text.trim().takeIf { it.isNotEmpty() }?.split(Regex("\\s+"))?.size ?: 0
                    }
                    Text(
                        text = "$words kelime",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    IconButton(
                        onClick = { showSearch = !showSearch },
                        modifier = Modifier.testTag("reader_search_toggle")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = stringResource(R.string.doc_search_hint),
                            tint = if (showSearch) CinemaAmber else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }

        if (!bannerHint.isNullOrBlank()) {
            Surface(color = CloudCyan.copy(alpha = 0.12f), modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = bannerHint,
                    style = MaterialTheme.typography.labelSmall,
                    color = CloudCyan,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                )
            }
        }

        if (showSearch) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(ObsidianSurfaceElevated)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text(stringResource(R.string.doc_search_hint)) },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = CinemaAmber,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline
                    ),
                    modifier = Modifier.weight(1f)
                )
                if (searchQuery.isNotEmpty()) {
                    Text(
                        text = "$matchCount eşleşme",
                        style = MaterialTheme.typography.labelSmall,
                        color = CinemaAmber
                    )
                }
                IconButton(onClick = {
                    searchQuery = ""
                    showSearch = false
                }) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.search_clear))
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        val paragraphs = remember(text) { text.split("\n") }
        val filtered = remember(paragraphs, searchQuery) {
            if (searchQuery.isBlank()) paragraphs
            else paragraphs.filter { it.contains(searchQuery, ignoreCase = true) }
        }

        SelectionContainer {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (filtered.isEmpty()) {
                    Text(
                        text = if (searchQuery.isNotBlank()) "Aramanızla eşleşen satır bulunamadı." else "(Belge boş)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    filtered.forEach { para ->
                        if (para.isBlank()) {
                            Spacer(modifier = Modifier.height(6.dp))
                        } else {
                            Text(
                                text = para,
                                color = MaterialTheme.colorScheme.onBackground,
                                fontSize = fontSizeSp.sp,
                                lineHeight = (fontSizeSp * 1.48f).sp
                            )
                        }
                    }
                }
            }
        }
    }
}
