package pl.family.airchat.ui

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.LruCache
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import pl.family.airchat.core.BlobStore
import pl.family.airchat.core.ChatMessage
import pl.family.airchat.core.Crypto
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.roundToInt

object Photos {
    private const val MAX_SIDE = 1600
    private const val MAX_BYTES = 400 * 1024
    private const val THUMB_SIDE = 80

    class Prepared(val jpeg: ByteArray, val width: Int, val height: Int, val thumb: ByteArray)

    private val cache = object : LruCache<String, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    /** Zmniejsza zdjęcie do rozmiaru rozsądnego dla Bluetooth. ImageDecoder sam uwzględnia obrót z EXIF. */
    fun prepare(context: Context, uri: Uri): Prepared {
        val bitmap = decode(ImageDecoder.createSource(context.contentResolver, uri), MAX_SIDE)
        var quality = 82
        var jpeg = jpeg(bitmap, quality)
        while (jpeg.size > MAX_BYTES && quality > 40) {
            quality -= 12
            jpeg = jpeg(bitmap, quality)
        }
        val scale = THUMB_SIDE.toFloat() / max(bitmap.width, bitmap.height)
        val thumb = Bitmap.createScaledBitmap(
            bitmap, (bitmap.width * scale).roundToInt().coerceAtLeast(1), (bitmap.height * scale).roundToInt().coerceAtLeast(1), true
        )
        return Prepared(jpeg, bitmap.width, bitmap.height, jpeg(thumb, 50))
    }

    fun load(blobs: BlobStore, message: ChatMessage, maxSide: Int): Bitmap? {
        val photo = message.body.photo ?: return null
        val key = "${message.blobId}:$maxSide"
        cache.get(key)?.let { return it }
        if (!blobs.has(message.blobId)) return null
        return runCatching {
            decode(ImageDecoder.createSource(ByteBuffer.wrap(Crypto.open(photo.key, blobs.bytes(message.blobId)))), maxSide)
        }.getOrNull()?.also { cache.put(key, it) }
    }

    fun thumb(message: ChatMessage): Bitmap? =
        message.body.photo?.thumb?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }

    fun saveToGallery(context: Context, blobs: BlobStore, message: ChatMessage): Boolean = runCatching {
        val data = Crypto.open(message.body.photo!!.key, blobs.bytes(message.blobId))
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "czat_${message.wallTs}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Rodzinny Czat")
        })!!
        resolver.openOutputStream(uri)!!.use { it.write(data) }
    }.isSuccess

    fun qr(text: String): Bitmap {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 2))
        val pixels = IntArray(matrix.width * matrix.height) {
            if (matrix[it % matrix.width, it / matrix.width]) Color.BLACK else Color.WHITE
        }
        return Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
    }

    private fun decode(source: ImageDecoder.Source, maxSide: Int): Bitmap =
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val scale = maxSide.toFloat() / max(info.size.width, info.size.height)
            if (scale < 1) decoder.setTargetSize(
                (info.size.width * scale).roundToInt().coerceAtLeast(1), (info.size.height * scale).roundToInt().coerceAtLeast(1)
            )
        }

    private fun jpeg(bitmap: Bitmap, quality: Int): ByteArray =
        ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
}
