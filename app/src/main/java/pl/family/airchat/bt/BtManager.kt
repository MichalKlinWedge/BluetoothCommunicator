package pl.family.airchat.bt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.SystemClock
import pl.family.airchat.core.Engine
import pl.family.airchat.core.Store
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Łączy telefony przez Bluetooth Classic (RFCOMM). Nasłuchuje i jednocześnie sam dzwoni
 * do znanych członków rodziny oraz do sparowanych telefonów.
 */
@SuppressLint("MissingPermission") // Uprawnienie sprawdza ChatService przed startem.
class BtManager(
    context: Context,
    private val engine: Engine,
    private val store: Store,
    private val myId: String,
    private val log: (String) -> Unit,
) {
    private class Target(var failures: Int = 0, var nextTry: Long = 0)

    private val adapter: BluetoothAdapter? = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val targets = ConcurrentHashMap<String, Target>()
    private val servers = ConcurrentHashMap.newKeySet<BluetoothServerSocket>()
    private val sockets = ConcurrentHashMap.newKeySet<BluetoothSocket>()
    private val wake = Object()
    @Volatile private var generation = 0
    @Volatile private var running = false

    val enabled get() = adapter?.isEnabled == true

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
        log("Bluetooth działa, czekam na rodzinę")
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
            val quiet = engine.busy && now() - lastDial < 60_000
            val next = if (quiet) null else runCatching { nextTarget() }.getOrNull()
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

    private fun dial(address: String) {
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
        } catch (e: Exception) {
            target.failures++
            val isMember = store.members().any { it.address == address }
            val limit = if (isMember) 45_000L else 300_000L
            target.nextTry = now() + minOf(limit, 4000L shl minOf(target.failures - 1, 7))
            if (target.failures <= 2) log("${runCatching { device.name }.getOrNull() ?: address}: brak odpowiedzi")
        }
    }

    private fun serve(socket: BluetoothSocket, initiator: Boolean) {
        val address = socket.remoteDevice.address
        sockets += socket
        try {
            engine.serve(socket.inputStream, socket.outputStream, initiator, address) { socket.close() }
            targets[address] = Target(nextTry = now() + 1500)
        } catch (e: IOException) {
            log("${runCatching { socket.remoteDevice.name }.getOrNull() ?: address}: ${e.message}")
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
        val UUID_PLAIN: UUID = UUID.fromString("7a1c0de4-52b1-4f0e-9d0b-6c1f5a3e2b01")
        val UUID_SECURE: UUID = UUID.fromString("7a1c0de4-52b1-4f0e-9d0b-6c1f5a3e2b02")
    }
}
