package com.example.data.cache

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.DriveImage
import com.example.data.model.MediaFileClassifier
import com.example.data.model.MediaSourceConfig
import com.example.data.model.ThumbnailState
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VideoThumbnailEngineTest {

    @Test
    fun `decodes and caches thumbnail for local image file`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(context.cacheDir, "test_img_thumbs").apply {
            deleteRecursively()
            mkdirs()
        }
        val sampleFile = File(tempDir, "foto #1 (özel).jpg")
        val bmp = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.rgb(220, 140, 40))
        FileOutputStream(sampleFile).use { out ->
            bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
        }
        bmp.recycle()

        val engine = VideoThumbnailEngine(
            context = context,
            okHttpClient = OkHttpClient(),
            tokenProvider = { null }
        )
        engine.clearCache()

        val driveImage = DriveImage(
            id = MediaFileClassifier.safeStableId("loc", sampleFile.absolutePath),
            name = sampleFile.name,
            mimeType = "image/jpeg",
            sizeBytes = sampleFile.length(),
            modifiedTime = null,
            driveThumbnailLink = null,
            hasDriveThumbnail = false,
            width = null,
            height = null,
            fileExtension = "jpg",
            customMediaUrl = Uri.fromFile(sampleFile).toString(),
            sourceId = MediaSourceConfig.LOCAL_DEVICE_ID,
            nativeId = sampleFile.absolutePath,
            parentFolderId = tempDir.absolutePath
        )

        val state = engine.loadOrFetchImageThumbnail(driveImage)
        assertTrue("Expected ThumbnailState.Ready but got $state", state is ThumbnailState.Ready)
        val cachedFile = File((state as ThumbnailState.Ready).localFilePath)
        assertTrue("Expected cached thumbnail file to exist and be non-empty", cachedFile.exists() && cachedFile.length() > 0L)
    }
}
