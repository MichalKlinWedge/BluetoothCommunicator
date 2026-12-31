package pl.family.airchat

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import android.os.Environment
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import pl.family.airchat.bt.Notifier
import pl.family.airchat.core.BlobStore
import pl.family.airchat.core.Body
import pl.family.airchat.core.ChatMessage
import pl.family.airchat.core.Crypto
import pl.family.airchat.core.GROUP
import pl.family.airchat.core.Photo
import pl.family.airchat.ui.Photos
import java.io.File

/** Zamienniki funkcji, których Android 8 nie ma: zdjęcia, galeria i powiadomienia. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [26], application = Application::class)
class OldAndroidTest {
    private val app = RuntimeEnvironment.getApplication()

    /** Lewa połowa czerwona, prawa niebieska. */
    private fun photo(orientation: Int): File {
        val bitmap = Bitmap.createBitmap(2400, 1200, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.BLUE)
        bitmap.setPixels(IntArray(1200 * 1200) { Color.RED }, 0, 1200, 0, 0, 1200, 1200)
        val file = File(app.cacheDir, "exif$orientation.jpg")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        ExifInterface(file.path).apply { setAttribute(ExifInterface.TAG_ORIENTATION, "$orientation"); saveAttributes() }
        return file
    }

    private fun Bitmap.isRed(x: Int, y: Int) = getPixel(x, y).let { Color.red(it) > 200 && Color.blue(it) < 60 }

    @Test
    fun photoIsScaledAndRotated() {
        // Gdzie po obrocie trafia czerwona połowa: L, P, G(óra), D(ół).
        val expected = mapOf(1 to 'L', 2 to 'P', 3 to 'P', 4 to 'L', 5 to 'G', 6 to 'G', 7 to 'D', 8 to 'D')
        for ((orientation, side) in expected) {
            val bitmap = Photos.decodeBefore28(photo(orientation).readBytes(), 1600)
            val upright = side in "GD"
            assertEquals("EXIF $orientation", if (upright) 800 to 1600 else 1600 to 800, bitmap.width to bitmap.height)
            val (w, h) = bitmap.width to bitmap.height
            val actual = when {
                upright -> if (bitmap.isRed(w / 2, h / 8)) 'G' else 'D'
                else -> if (bitmap.isRed(w / 8, h / 2)) 'L' else 'P'
            }
            assertEquals("EXIF $orientation", side, actual)
        }
        val prepared = Photos.prepare(app, Uri.fromFile(photo(6)))
        assertEquals(800 to 1600, prepared.width to prepared.height)
    }

    @Test
    fun photoIsSavedToPictures() {
        val blobs = BlobStore(File(app.filesDir, "photos"))
        val key = Crypto.randomBytes(32)
        val jpeg = photo(1).readBytes()
        val blob = blobs.put(Crypto.seal(key, jpeg))
        val message = ChatMessage("a", 1, GROUP, 123, blob, Body("", Photo(key, 1, 1, ByteArray(0))))
        assertTrue(Photos.saveToGallery(app, blobs, message))
        val pictures = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
        assertArrayEquals(jpeg, File(pictures, "Rodzinny Czat/czat_123.jpg").readBytes())
    }

    @Test
    fun messageNotificationShowsSenders() {
        val messages = listOf(ChatMessage("a", 1, GROUP, 1, "", Body("Cześć")), ChatMessage("b", 1, GROUP, 2, "", Body("Hej")))
        Notifier(app).showMessages(GROUP, messages, mapOf("a" to "Ania"))
        val shown = app.getSystemService(NotificationManager::class.java).activeNotifications.single().notification
        assertEquals("Rodzina", shown.extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE).toString())
        val lines = shown.extras.getParcelableArray(Notification.EXTRA_MESSAGES)!!.map { it as android.os.Bundle }
        assertEquals(listOf("Ania: Cześć", "Ktoś: Hej"), lines.map { "${it.getCharSequence("sender")}: ${it.getCharSequence("text")}" })
    }
}
