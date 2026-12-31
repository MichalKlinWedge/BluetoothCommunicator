package pl.family.airchat

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.os.Looper
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBluetoothDevice
import pl.family.airchat.bt.BtManager
import pl.family.airchat.core.BlobStore
import pl.family.airchat.core.Engine
import pl.family.airchat.core.Identity
import pl.family.airchat.core.Store
import java.nio.file.Files
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/** Wyszukiwanie po zeskanowaniu kodu: parujemy tylko telefon z kodu, nigdy obcego. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 34], application = Application::class)
class SearchTest {
    @Test
    fun findsAndPairsOnlyInviter() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        val adapter = app.getSystemService(BluetoothManager::class.java).adapter
        shadowOf(adapter).setState(BluetoothAdapter.STATE_ON)
        val me = Identity.create("Ania")
        val store = Store(app, me.id)
        val engine = Engine(me, store, BlobStore(Files.createTempDirectory("search").toFile()), object : Engine.Listener {})
        val logs = CopyOnWriteArrayList<String>()
        val bt = BtManager(app, engine, store, me.id, "Telefon Taty") { logs += it }
        fun phone(address: String, name: String) = ShadowBluetoothDevice.newInstance(address).also {
            shadowOf(it).setName(name)
            shadowOf(it).setBluetoothClass(BluetoothClass::class.java.getDeclaredConstructor(Int::class.java).apply { isAccessible = true }.newInstance(0x20C))
            shadowOf(it).setCreatedBond(true)
        }
        val stranger = phone("00:11:22:33:44:01", "Obcy telefon")
        val dad = phone("00:11:22:33:44:02", "Telefon Taty")
        bt.start()
        bt.search()
        assertTrue(bt.searching.value)
        fun waitFor(text: String) {
            val end = System.nanoTime() + 20_000_000_000L
            while (logs.none { text in it }) {
                if (System.nanoTime() > end) throw AssertionError("Brak „$text”: $logs")
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200)) // Przesuwa też zegar systemowy.
                Thread.sleep(20)
            }
        }
        val end = System.nanoTime() + 10_000_000_000L
        while (!adapter.isDiscovering && System.nanoTime() < end) Thread.sleep(10)
        listOf(stranger, dad).forEach { app.sendBroadcast(Intent(BluetoothDevice.ACTION_FOUND).putExtra(BluetoothDevice.EXTRA_DEVICE, it)) }
        waitFor("Paruję z Telefon Taty")
        assertTrue(logs.any { it == "W pobliżu: Obcy telefon" })
        assertFalse(logs.any { "Paruję z Obcy" in it })
        assertFalse("Wyszukiwanie musi się skończyć przed łączeniem", adapter.isDiscovering)
        bt.stop()
        engine.shutdown()
    }
}
