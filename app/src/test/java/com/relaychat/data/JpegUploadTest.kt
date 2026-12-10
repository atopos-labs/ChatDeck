package com.relaychat.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.Random
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class JpegUploadTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun largeCameraJpegProducesBoundedUploadsWithoutChangingSavedPhoto() {
        val id = UUID.randomUUID().toString()
        val source = folder.newFile(id)
        val width = 3072
        val height = 4096
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val random = Random(13)
            val row = IntArray(width)
            for (y in 0 until height) {
                for (x in row.indices) row[x] = random.nextInt() or 0xff000000.toInt()
                bitmap.setPixels(row, 0, width, 0, y, width, 1)
            }
            source.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 72, it)) }
        } finally {
            bitmap.recycle()
        }
        // The camera size shown in the report exceeds AnonRouter's per-image data URL limit.
        assertTrue("Source is ${source.length()} bytes", 4 * ((source.length() + 2) / 3) > 7_000_000)
        val digest = MessageDigest.getInstance("SHA-256")
        val original = digest.digest(source.readBytes())
        val store = AttachmentStore(RuntimeEnvironment.getApplication(), folder.root)
        val photo = ChatAttachment(id, "Camera.jpg", JPEG_MIME_TYPE, source.length())
        for (budget in listOf(ANONROUTER_JPEG_BYTES, SMALL_JPEG_BYTES)) {
            val input = store.input(photo, budget)
            assertEquals(JPEG_MIME_TYPE, input.mediaType)
            assertTrue("data:image/jpeg;base64,".length + input.base64.length < 7_000_000)
            val bytes = Base64.getDecoder().decode(input.base64)
            assertTrue(bytes.size in 1..budget)
            val result = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            assertTrue(result.width < result.height)
            result.recycle()
        }
        assertArrayEquals(original, digest.digest(source.readBytes()))
        assertEquals(listOf(id), folder.root.list()!!.toList())
    }

    @Test fun uploadNormalizesExifRotationAndPreservesAlreadySmallJpegs() {
        val source = folder.newFile("rotated.jpg")
        val bitmap = Bitmap.createBitmap(1280, 640, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(1280 * 640)
        val random = Random(22)
        for (i in pixels.indices) pixels[i] = random.nextInt() or 0xff000000.toInt()
        bitmap.setPixels(pixels, 0, 1280, 0, 0, 1280, 640)
        source.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
        bitmap.recycle()
        ExifInterface(source.path).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        val original = source.readBytes()
        assertArrayEquals(original, source.jpegForUpload(original.size))
        val bytes = source.jpegForUpload(100_000)
        val result = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        assertTrue(result.height > result.width)
        result.recycle()
        assertArrayEquals(original, source.readBytes())
    }
}
