package pl.family.airchat

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import pl.family.airchat.core.Body
import pl.family.airchat.core.Crypto
import pl.family.airchat.core.Envelope
import pl.family.airchat.core.GROUP
import pl.family.airchat.core.Have
import pl.family.airchat.core.Identity
import pl.family.airchat.core.Member
import pl.family.airchat.core.Photo
import pl.family.airchat.core.Status
import pl.family.airchat.ui.Photos
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/** Przechodzi przez prawdziwe ekrany i zapisuje ich obrazy w build/ekrany. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [26, 34], qualifiers = "pl-w400dp-h800dp-port-xhdpi")
class ScreensTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = RuntimeEnvironment.getApplication() as App
    private val ania = Identity.create("Ania")
    private val babcia = Identity.create("Babcia Zosia")

    @Before
    fun phoneIsReady() {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        shadowOf(app.getSystemService(BluetoothManager::class.java).adapter).setState(BluetoothAdapter.STATE_ON)
        app.refreshBluetooth()
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        val view = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(Canvas(bitmap)) }
        val dir = File("build/ekrany/api${Build.VERSION.SDK_INT}").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun waitText(text: String) =
        rule.waitUntil(10_000) { rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }

    private fun landscape(): ByteArray {
        val bitmap = Bitmap.createBitmap(3000, 2000, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawPaint(Paint().apply {
            shader = LinearGradient(0f, 0f, 0f, 2000f, intArrayOf(0xFF2A6FB5.toInt(), 0xFFF6C28B.toInt(), 0xFF49637A.toInt()), null, Shader.TileMode.CLAMP)
        })
        return java.io.ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray()
    }

    private fun startFamily() {
        rule.onNodeWithText("Załóż rodzinę").assertIsNotEnabled()
        rule.onNode(hasSetTextAction()).performTextInput("Tata")
        shot("1-start")
        rule.onNodeWithText("Załóż rodzinę").performClick()
        waitText("Nie ma tu jeszcze nikogo")
        shot("2-pusta-lista")
    }

    @Test
    fun wholeFlow() {
        startFamily()
        val s = app.session!!
        listOf(ania, babcia).forEach { s.engine.addMember(Member(it.id, it.name, it.publicKey, 1)) }
        waitText("Jeszcze nie połączono z: Ania, Babcia Zosia")
        shot("2b-szukanie")
        val t = System.currentTimeMillis()
        val file = File(app.cacheDir, "widok.jpg").apply { writeBytes(landscape()) }
        val p = Photos.prepare(app, Uri.fromFile(file))
        assertEquals(1600, p.width)
        assertTrue("Zdjęcie: ${p.jpeg.size}, miniatura: ${p.thumb.size}", p.jpeg.size < 400 * 1024 && p.thumb.size < 8 * 1024)
        val key = Crypto.randomBytes(32)
        val blob = s.blobs.put(Crypto.seal(key, p.jpeg))
        fun incoming(who: Identity, seq: Long, body: Body, blobId: String = "") = body.encode().let {
            s.store.insert(Envelope(who.id, seq, GROUP, t - 60_000 + seq, t - 60_000, blobId, if (blobId.isEmpty()) 0 else s.blobs.size(blobId), it), it)
        }
        incoming(babcia, 1, Body("Siedzę w 14C, macie coś do jedzenia?"))
        incoming(ania, 2, Body("Widok z mojego okna", Photo(key, p.width, p.height, p.thumb)), blob)
        app.onOnline(setOf(ania.id))
        app.onChanged()
        waitText("Widok z mojego okna")
        assertEquals(2, s.store.unreadCounts()[GROUP])
        shot("3-lista")

        rule.onNodeWithText("Rodzina").performClick()
        waitText("Siedzę w 14C")
        rule.onNode(hasSetTextAction()).performTextInput("Mam kanapki, zaraz podam")
        rule.onNodeWithContentDescription("Wyślij").performClick()
        waitText("Mam kanapki")
        waitText("czeka na zasięg")
        s.store.mergeHaves(listOf(Have(ania.id, s.engine.me.id, 1)))
        app.onChanged()
        waitText("dostarczone 1 z 2")
        rule.waitUntil(10_000) { s.store.unreadCounts().isEmpty() }
        app.onTransfer(blob, 45)
        waitText("Odbieranie 45%")
        shot("4-rozmowa")
        app.onTransfer(blob, null)

        val photo = s.store.conversation(GROUP, 10).first { it.body.photo != null }
        assertNotNull(Photos.load(s.blobs, photo, 900))
        rule.waitUntil(10_000) {
            runCatching { rule.onNodeWithContentDescription("Zdjęcie").performClick() }
            rule.onAllNodes(androidx.compose.ui.test.hasContentDescription("Zapisz w galerii")).fetchSemanticsNodes().isNotEmpty()
        }
        rule.waitUntil(10_000) { rule.onAllNodes(androidx.compose.ui.test.hasContentDescription("Zdjęcie")).fetchSemanticsNodes().isNotEmpty() }
        shot("5-zdjecie")
        rule.onNodeWithContentDescription("Wstecz").performClick()
        waitText("Siedzę w 14C")
        rule.onNodeWithContentDescription("Wstecz").performClick()

        waitText("Rodzinny Czat")
        rule.onNodeWithContentDescription("Dodaj osobę").performClick()
        waitText("Zeskanujcie kod")
        rule.waitUntil(10_000) { rule.onAllNodes(androidx.compose.ui.test.hasContentDescription("Kod zaproszenia")).fetchSemanticsNodes().isNotEmpty() }
        shot("6-dodaj")
        rule.onNodeWithContentDescription("Wstecz").performClick()
        rule.onNodeWithContentDescription("Ustawienia").performClick()
        waitText("Wersja 1.")
        shot("7-ustawienia")
        app.updater.state.value = Updater.State.Ready("9.9", File("x.apk"))
        waitText("pobrana 9.9")
        rule.onNodeWithContentDescription("Wstecz").performClick()
        waitText("Wersja 9.9 jest pobrana")
        rule.onNodeWithText("Zainstaluj").assertIsDisplayed()
        shot("8-aktualizacja")
    }

    @Test
    fun lastSeenAndLocation() {
        startFamily()
        val s = app.session!!
        listOf(ania, babcia).forEach { s.engine.addMember(Member(it.id, it.name, it.publicKey, 1, "00:11:22:33:44:0${it.name.length % 10}", 1)) }
        val yesterday = LocalDate.now().minusDays(1).atTime(14, 5).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        s.store.mergeStatus(Status(babcia.id, yesterday, yesterday, 52.2297, 21.0122, 12f))
        app.onOnline(setOf(ania.id))
        app.onChanged()
        waitText("Ostatnio w zasięgu:")
        waitText(", 14:05")
        waitText("Czy rodzina ma widzieć")
        shot("9-ostatnio")
        rule.onNodeWithText("Udostępnij").performClick()
        rule.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); app.locator.sharing.value == true }
        // Ktoś jest w zasięgu, więc odczyt z GPS trafia do bazy.
        rule.runOnUiThread { app.locator.update(true) }
        val gps = app.getSystemService(LocationManager::class.java)
        shadowOf(gps).simulateLocation(Location(LocationManager.GPS_PROVIDER).apply {
            latitude = 50.0; longitude = 20.0; accuracy = 7f
            time = System.currentTimeMillis(); elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        })
        rule.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); s.store.status(s.engine.me.id)?.lat == 50.0 }

        rule.onNodeWithText("Babcia Zosia").performClick()
        waitText("ostatnio w zasięgu:")
        waitText("52.22970, 21.01220 · z dokładnością do 12 m")
        shot("10-polozenie")
        rule.onNodeWithText("Mapa").performClick()
        rule.waitForIdle()
        assertEquals("geo:52.22970,21.01220?q=52.22970,21.01220(Babcia%20Zosia)", shadowOf(app).nextGeoIntent())
        rule.onNodeWithContentDescription("Wstecz").performClick()

        rule.onNodeWithContentDescription("Ustawienia").performClick()
        waitText("Udostępniaj rodzinie moje położenie")
        shot("11-ustawienia-polozenie")
        rule.runOnUiThread { app.shareLocation(false) }
        rule.waitUntil(10_000) { s.store.status(s.engine.me.id)?.hasLocation == false }
    }

    private fun org.robolectric.shadows.ShadowApplication.nextGeoIntent(): String? =
        generateSequence { nextStartedActivity }.mapNotNull { it.dataString }.firstOrNull { it.startsWith("geo:") }
}
