package pl.family.airchat.bt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import android.os.Build
import android.os.SystemClock
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.flow.MutableStateFlow
import pl.family.airchat.core.Engine
import pl.family.airchat.core.Store
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Łączy telefony przez Bluetooth Classic (RFCOMM). Nasłuchuje i jednocześnie sam dzwoni
 * do znanych członków rodziny oraz do sparowanych telefonów.
 */
@SuppressLint("MissingPermission") // Uprawnienie sprawdza ChatService przed startem.
class BtManager(
    private val context: Context,
    private val engine: Engine,
    private val store: Store,
    private val myId: String,
    /** Nazwa Bluetooth telefonu z kodu QR; pusta, gdy nieznana. */
    private val invitedBy: String,
    private val log: (String) -> Unit,
) {
    private class Target(var failures: Int = 0, var nextTry: Long = 0)

    private val adapter: BluetoothAdapter? = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val targets = ConcurrentHashMap<String, Target>()
    private val servers = ConcurrentHashMap.newKeySet<BluetoothServerSocket>()
    private val sockets = ConcurrentHashMap.newKeySet<BluetoothSocket>()
    private val wake = Object()
    private val dialLock = Any()
    @Volatile private var discovering = false
    @Volatile private var generation = 0
    @Volatile private var running = false

    val enabled get() = adapter?.isEnabled == true
    val searching = MutableStateFlow(false)

    fun phoneName(): String = runCatching { adapter?.name }.getOrNull().orEmpty()

    @Synchronized
    fun start() {
        if (running || !enabled) return
        running = true
        val gen = ++generation
        targets.clear()
        // Drugi, zabezpieczony kanał jest zapasem dla telefonów, które odrzucają pierwszy.
        spawn("accept") { acceptLoop(gen, secure = false) }
        spawn("accept-secure") { acceptLoop(gen, secure = true) }
        spawn("dial") { dialLoop(gen) }
        val paired = runCatching { adapter!!.bondedDevices.orEmpty().filter(::mayBePhone).map { it.name ?: it.address } }.getOrDefault(emptyList())
        log("Bluetooth działa. Sparowane telefony: ${paired.joinToString().ifEmpty { "brak" }}")
    }

    @Synchronized
    fun stop() {
        if (!running) return
        running = false
        generation++
        servers.forEach { runCatching { it.close() } }
        servers.clear()
        sockets.forEach { runCatching { it.close() } }
        sockets.clear()
        synchronized(wake) { wake.notifyAll() }
    }

    /** Ponawia wszystkie próby od razu, np. po otwarciu aplikacji. */
    fun retryNow() {
        targets.clear()
        synchronized(wake) { wake.notifyAll() }
    }

    private fun acceptLoop(gen: Int, secure: Boolean) {
        while (alive(gen)) {
            try {
                val server = if (secure) adapter!!.listenUsingRfcommWithServiceRecord(NAME, UUID_SECURE)
                else adapter!!.listenUsingInsecureRfcommWithServiceRecord(NAME, UUID_PLAIN)
                servers += server
                try {
                    while (alive(gen)) {
                        val socket = server.accept()
                        spawn("rx") { serve(socket, initiator = false) }
                    }
                } finally {
                    servers -= server
                    runCatching { server.close() }
                }
            } catch (e: Exception) {
                if (!alive(gen)) return
                log("Nasłuch przerwany: ${e.message}")
                SystemClock.sleep(3000)
            }
        }
    }

    private fun dialLoop(gen: Int) {
        var lastDial = 0L
        while (alive(gen)) {
            // W trakcie pobierania zdjęcia szukanie nieobecnych zabierałoby pasmo.
            val quiet = discovering || engine.busy && now() - lastDial < 60_000
            val next = if (quiet) null else try { nextTarget() } catch (e: Exception) {
                log("Błąd wyboru telefonu: $e")
                null
            }
            if (next == null) {
                synchronized(wake) { if (alive(gen)) wake.wait(1000) }
                continue
            }
            lastDial = now()
            dial(next)
        }
    }

    private fun nextTarget(): String? {
        val now = now()
        val online = engine.onlineAddresses
        val members = store.members().filter { it.id != myId && it.address.isNotEmpty() }
        val known = members.mapTo(HashSet()) { it.address }
        val strangers = adapter!!.bondedDevices.orEmpty().filter { it.address !in known && mayBePhone(it) }.map { it.address }
        members.forEach { m ->
            // Zaczyna telefon z mniejszym identyfikatorem, drugi czeka, żeby nie dzwoniły naraz.
            targets.getOrPut(m.address) { Target(nextTry = if (myId < m.id) now else now + 8000) }
        }
        strangers.forEach { targets.getOrPut(it) { Target(nextTry = now + (0..3000).random()) } }
        return (known + strangers).filter { it !in online && BluetoothAdapter.checkBluetoothAddress(it) }
            .map { it to targets.getValue(it) }
            .filter { it.second.nextTry <= now }
            .minByOrNull { it.second.nextTry }?.first
    }

    private fun mayBePhone(device: BluetoothDevice) = when (device.bluetoothClass?.majorDeviceClass) {
        BluetoothClass.Device.Major.PHONE, BluetoothClass.Device.Major.COMPUTER,
        BluetoothClass.Device.Major.UNCATEGORIZED, BluetoothClass.Device.Major.MISC, null -> true
        else -> false
    }

    /** Zwraca true, gdy telefon przyjął połączenie; rozpoznanie rodziny następuje później. */
    private fun dial(address: String): Boolean = synchronized(dialLock) {
        val target = targets.getOrPut(address) { Target() }
        val device = adapter!!.getRemoteDevice(address)
        val bonded = device.bondState == BluetoothDevice.BOND_BONDED
        val secure = bonded && target.failures % 2 == 1
        try {
            val socket = if (secure) device.createRfcommSocketToServiceRecord(UUID_SECURE)
            else device.createInsecureRfcommSocketToServiceRecord(UUID_PLAIN)
            try {
                socket.connect()
            } catch (e: Exception) {
                runCatching { socket.close() }
                throw e
            }
            // Bez tego ponowna próba ruszyłaby, zanim silnik rozpozna rozmówcę.
            target.nextTry = now() + 20_000
            spawn("rx") { serve(socket, initiator = true) }
            true
        } catch (e: Exception) {
            target.failures++
            val isMember = store.members().any { it.address == address }
            val limit = if (isMember) 45_000L else 300_000L
            target.nextTry = now() + minOf(limit, 4000L shl minOf(target.failures - 1, 7))
            if (target.failures <= 3) log("${nameOf(device)}: nie odpowiada (${e.message})")
            false
        }
    }

    // --- Wyszukiwanie przy dołączaniu do rodziny ---

    /**
     * Szuka widocznych telefonów i łączy się z tym, który zna klucz rodziny, a potem paruje go na stałe.
     * Drugi telefon musi być w tym czasie widoczny (ekran „Dodaj osobę”).
     */
    fun search() {
        if (!enabled || !searching.compareAndSet(expect = false, update = true)) return
        spawn("search") {
            try {
                log("Szukam telefonu rodziny" + if (invitedBy.isEmpty()) "" else ": $invitedBy")
                val found = (1..SEARCH_ROUNDS).any { running && searchRound() }
                if (!found) log("Nie znaleziono telefonu rodziny. Sprawdź, czy tamten telefon ma otwarte „Dodaj osobę”.")
            } finally {
                discovering = false
                runCatching { adapter!!.cancelDiscovery() }
                searching.value = false
            }
        }
    }

    private fun searchRound(): Boolean {
        val before = engine.onlineAddresses
        val phones = discover()
        // Najpierw telefon, którego nazwa była w kodzie QR.
        for (device in phones.sortedByDescending { isInviter(it) }) {
            if (device.address in engine.onlineAddresses) continue
            if (dial(device.address) && waitUntil(8000) { device.address in engine.onlineAddresses }) {
                pair(device)
                return true
            }
            // Niektóre telefony nie przyjmują połączeń bez parowania. Obcych telefonów nie parujemy.
            if (isInviter(device) && device.bondState != BluetoothDevice.BOND_BONDED) {
                pair(device)
                if (waitUntil(30_000) { device.bondState == BluetoothDevice.BOND_BONDED } &&
                    dial(device.address) && waitUntil(8000) { device.address in engine.onlineAddresses }
                ) return true
            }
        }
        return (engine.onlineAddresses - before).isNotEmpty()
    }

    private fun discover(): Collection<BluetoothDevice> {
        val found = ConcurrentHashMap<String, BluetoothDevice>()
        val done = CountDownLatch(1)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == BluetoothAdapter.ACTION_DISCOVERY_FINISHED) return done.countDown()
                @Suppress("DEPRECATION")
                val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
                if (!mayBePhone(device)) return
                if (found.put(device.address, device) == null) log("W pobliżu: ${nameOf(device)}")
                if (isInviter(device)) done.countDown()
            }
        }
        context.registerReceiver(receiver, IntentFilter(BluetoothDevice.ACTION_FOUND).apply {
            addAction(BluetoothDevice.ACTION_NAME_CHANGED)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
        })
        try {
            discovering = true
            // Trwająca próba połączenia zakłóca wyszukiwanie, więc czekamy na jej koniec.
            val started = synchronized(dialLock) { adapter!!.startDiscovery() }
            if (!started) {
                val location = context.getSystemService(LocationManager::class.java)
                if (Build.VERSION.SDK_INT < 31 && !LocationManagerCompat.isLocationEnabled(location)) log("Włącz lokalizację w telefonie. Ten Android wymaga jej do wyszukiwania.")
                else log("Telefon odmówił wyszukiwania")
                SystemClock.sleep(3000)
            } else done.await(15, TimeUnit.SECONDS)
        } finally {
            context.unregisterReceiver(receiver)
            // Łączenie w trakcie wyszukiwania zwykle się nie udaje.
            runCatching { adapter!!.cancelDiscovery() }
            discovering = false
        }
        return found.values
    }

    /** Parowanie sprawia, że telefony znajdą się później bez wyszukiwania. */
    private fun pair(device: BluetoothDevice) {
        if (device.bondState != BluetoothDevice.BOND_NONE) return
        log("Paruję z ${nameOf(device)}. Potwierdź na obu telefonach.")
        if (!device.createBond()) log("${nameOf(device)}: parowanie nie ruszyło")
    }

    private fun isInviter(device: BluetoothDevice) = invitedBy.isNotEmpty() && device.name == invitedBy
    private fun nameOf(device: BluetoothDevice) = runCatching { device.name }.getOrNull() ?: device.address

    private fun waitUntil(ms: Long, condition: () -> Boolean): Boolean {
        val end = now() + ms
        while (!condition()) {
            if (now() > end) return false
            Thread.sleep(200)
        }
        return true
    }

    private fun serve(socket: BluetoothSocket, initiator: Boolean) {
        val address = socket.remoteDevice.address
        sockets += socket
        try {
            engine.serve(socket.inputStream, socket.outputStream, initiator, address) { socket.close() }
            targets[address] = Target(nextTry = now() + 1500)
        } catch (e: IOException) {
            log("${nameOf(socket.remoteDevice)}: ${e.message}")
            targets[address]?.let {
                it.failures++
                it.nextTry = now() + 30_000
            }
        } finally {
            sockets -= socket
            runCatching { socket.close() }
        }
    }

    private fun alive(gen: Int) = running && gen == generation
    private fun now() = SystemClock.elapsedRealtime()
    private fun spawn(name: String, block: () -> Unit) {
        Thread({
            try { block() } catch (e: Exception) { log("Błąd Bluetooth: $e") }
        }, "bt-$name").apply { isDaemon = true }.start()
    }

    private companion object {
        const val NAME = "RodzinnyCzat"
        const val SEARCH_ROUNDS = 6
        val UUID_PLAIN: UUID = UUID.fromString("7a1c0de4-52b1-4f0e-9d0b-6c1f5a3e2b01")
        val UUID_SECURE: UUID = UUID.fromString("7a1c0de4-52b1-4f0e-9d0b-6c1f5a3e2b02")
    }
}
