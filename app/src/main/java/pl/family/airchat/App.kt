package pl.family.airchat

import android.app.Application
import android.bluetooth.BluetoothManager
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import pl.family.airchat.bt.BtManager
import pl.family.airchat.bt.Notifier
import pl.family.airchat.core.BlobStore
import pl.family.airchat.core.ChatMessage
import pl.family.airchat.core.Crypto
import pl.family.airchat.core.Engine
import pl.family.airchat.core.Identity
import pl.family.airchat.core.Invite
import pl.family.airchat.core.Store
import java.io.File
import java.time.LocalTime
import java.time.temporal.ChronoUnit

/** Wszystko, co istnieje dopiero po założeniu rodziny lub dołączeniu do niej. */
class Session(val store: Store, val blobs: BlobStore, val engine: Engine, val bt: BtManager)

class App : Application(), Engine.Listener {
    lateinit var notifier: Notifier; private set
    lateinit var updater: Updater; private set
    lateinit var locator: Locator; private set

    private val _session = MutableStateFlow<Session?>(null)
    val sessionFlow: StateFlow<Session?> = _session
    val session get() = _session.value

    /** Rośnie po każdej zmianie danych; ekrany czytają wtedy bazę od nowa. */
    val version = MutableStateFlow(0L)
    val online = MutableStateFlow<Set<String>>(emptySet())
    val transfers = MutableStateFlow<Map<String, Int>>(emptyMap())
    val bluetoothOn = MutableStateFlow(false)
    val log = MutableStateFlow<List<String>>(emptyList())

    /** Rozmowa widoczna na ekranie; nie pokazujemy dla niej powiadomień. */
    @Volatile var visibleConversation: String? = null

    private val prefs by lazy { getSharedPreferences("identity", Context.MODE_PRIVATE) }

    override fun onCreate() {
        super.onCreate()
        notifier = Notifier(this)
        updater = Updater(this)
        locator = Locator(this, ::onLog) { l, ts ->
            // Odczyt mógł czekać w kolejce, gdy właściciel wyłączał udostępnianie.
            if (locator.sharing.value == true) session?.engine?.setLocation(l.latitude, l.longitude, l.accuracy, ts)
        }
        refreshBluetooth()
        loadIdentity()?.let(::open)
    }

    fun refreshBluetooth() {
        bluetoothOn.value = getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
    }

    fun createFamily(name: String) = open(Identity.create(name).also(::save))

    fun joinFamily(name: String, invite: Invite) {
        prefs.edit().putString("phone", invite.phoneName).apply()
        open(Identity.create(name, invite.familyKey).also(::save))
        session!!.engine.addMember(invite.member)
    }

    fun rename(name: String) {
        val engine = session?.engine ?: return
        val me = engine.me
        engine.rename(Identity(name, me.publicKey, me.privateKey, me.familyKey).also(::save))
    }

    /** Wyłączenie usuwa położenie także z telefonów rodziny. */
    fun shareLocation(on: Boolean) {
        locator.setSharing(on)
        if (!on) session?.engine?.clearLocation()
    }

    fun invite(): String? = session?.let { s ->
        s.store.member(s.engine.me.id)?.let { Invite(s.engine.me.familyKey, it, s.bt.phoneName()).encode() }
    }

    private fun open(me: Identity) {
        val store = Store(this, me.id)
        val blobs = BlobStore(File(filesDir, "photos"))
        val engine = Engine(me, store, blobs, this)
        _session.value = Session(store, blobs, engine, BtManager(this, engine, store, me.id, prefs.getString("phone", "")!!, ::onLog))
    }

    private fun save(me: Identity) {
        prefs.edit()
            .putString("name", me.name)
            .putString("pub", Crypto.b64(me.publicKey))
            .putString("priv", Crypto.b64(me.privateKey))
            .putString("family", Crypto.b64(me.familyKey))
            .commit()
    }

    private fun loadIdentity(): Identity? {
        val name = prefs.getString("name", null) ?: return null
        fun key(id: String) = Crypto.unb64(prefs.getString(id, null)!!)
        return Identity(name, key("pub"), key("priv"), key("family"))
    }

    // --- Zdarzenia silnika (wątek w tle) ---

    override fun onChanged() = version.update { it + 1 }

    override fun onOnline(ids: Set<String>) { online.value = ids }

    override fun onIncoming(message: ChatMessage) {
        val s = session ?: return
        val conv = message.conversation(s.engine.me.id)
        if (visibleConversation == conv) return
        notifier.showMessages(conv, s.store.unreadMessages(conv), s.store.members().associate { it.id to it.name })
    }

    override fun onTransfer(blobId: String, percent: Int?) =
        transfers.update { if (percent == null) it - blobId else it + (blobId to percent) }

    override fun onLog(text: String) =
        log.update { (listOf("${LocalTime.now().truncatedTo(ChronoUnit.SECONDS)}  $text") + it).take(200) }
}
