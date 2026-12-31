package pl.family.airchat

import android.app.Application
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import pl.family.airchat.core.BlobStore
import pl.family.airchat.core.ChatMessage
import pl.family.airchat.core.Crypto
import pl.family.airchat.core.Engine
import pl.family.airchat.core.Frame
import pl.family.airchat.core.GROUP
import pl.family.airchat.core.Have
import pl.family.airchat.core.Identity
import pl.family.airchat.core.Invite
import pl.family.airchat.core.Member
import pl.family.airchat.core.SecureLink
import pl.family.airchat.core.Status
import pl.family.airchat.core.Store
import java.io.File
import java.io.FilterOutputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.random.Random

/** Kilka „telefonów” połączonych gniazdami TCP zamiast Bluetooth; reszta kodu jest prawdziwa. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 34], application = Application::class)
class EngineTest {
    private val family = Crypto.randomBytes(32)
    private val phones = CopyOnWriteArrayList<Phone>()
    private val cables = CopyOnWriteArrayList<Cable>()

    private inner class Phone(name: String, key: ByteArray = family) : Engine.Listener {
        val me = Identity.create(name, key)
        val dir: File = Files.createTempDirectory("airchat").toFile()
        val store = Store(RuntimeEnvironment.getApplication(), me.id, "$name-${me.id}.db")
        val blobs = BlobStore(dir)
        val incoming = CopyOnWriteArrayList<ChatMessage>()
        val logs = CopyOnWriteArrayList<String>()
        val receivedBlobs = ConcurrentHashMap.newKeySet<String>()
        @Volatile var online = emptySet<String>()
        var engine = newEngine()

        init { phones += this }

        fun newEngine() = Engine(me, store, blobs, this, forwardDelayMs = 50, relayDelayMs = 200)
        override fun onOnline(ids: Set<String>) { online = ids }
        override fun onIncoming(message: ChatMessage) { incoming += message }
        override fun onLog(text: String) { logs += text }
        fun texts(conv: String) = store.conversation(conv, 1000).reversed().map { it.body.text }
    }

    /** Połączenie, które można zerwać; [bytesPerMs] ogranicza prędkość jak w Bluetooth. */
    private inner class Cable(a: Phone, b: Phone, bytesPerMs: Int = 0) {
        private val sockets: List<Socket>
        val errors = CopyOnWriteArrayList<Exception>()

        init {
            val server = ServerSocket(0)
            val left = Socket("127.0.0.1", server.localPort)
            val right = server.accept()
            server.close()
            sockets = listOf(left, right)
            fun run(p: Phone, s: Socket, initiator: Boolean, address: String) = thread(isDaemon = true) {
                val out = if (bytesPerMs == 0) s.getOutputStream() else Slow(s.getOutputStream(), bytesPerMs)
                try { p.engine.serve(s.getInputStream(), out, initiator, address) { s.close() } } catch (e: Exception) { errors += e }
            }
            run(a, left, true, "addr-${b.me.name}")
            run(b, right, false, "addr-${a.me.name}")
            cables += this
        }

        fun cut() = sockets.forEach { it.close() }
    }

    private class Slow(out: OutputStream, private val bytesPerMs: Int) : FilterOutputStream(out) {
        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            Thread.sleep((len / bytesPerMs).toLong())
        }
    }

    private fun until(what: String, seconds: Int = 10, condition: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (!condition()) {
            if (System.nanoTime() > end) throw AssertionError("Nie doczekano: $what\n" + phones.joinToString("\n") { "${it.me.name}: ${it.logs}" })
            Thread.sleep(10)
        }
    }

    private fun link(a: Phone, b: Phone, bytesPerMs: Int = 0) = Cable(a, b, bytesPerMs).also {
        until("połączenie ${a.me.name}-${b.me.name}") { b.me.id in a.online && a.me.id in b.online }
    }

    private fun knowEachOther(vararg list: Phone) = until("lista członków") { list.all { it.store.members().size == list.size } }

    @After
    fun cleanUp() {
        cables.forEach { it.cut() }
        phones.forEach { it.engine.shutdown() }
        Thread.sleep(100)
        phones.forEach { it.store.close(); it.dir.deleteRecursively() }
        phones.forEach { p -> assertTrue("${p.me.name}: ${p.logs}", p.logs.none { it.startsWith("Błąd") }) }
    }

    @Test
    fun groupAndPrivateMessages() {
        val (a, b, c) = listOf("Ania", "Bartek", "Celina").map { Phone(it) }
        link(a, b); link(b, c); link(a, c)
        knowEachOther(a, b, c)
        a.engine.sendText(GROUP, "Cześć wszystkim 👋")
        until("grupa") { listOf(b, c).all { it.texts(GROUP) == listOf("Cześć wszystkim 👋") } }
        b.engine.sendText(a.me.id, "tylko dla Ani")
        until("prywatna") { a.texts(b.me.id) == listOf("tylko dla Ani") }
        until("potwierdzenie") { Have(a.me.id, b.me.id, 1) in b.store.haves() }
        // C przekazuje kopię, ale jej nie widzi ani nie może odczytać.
        until("kopia u C") { c.store.maxSeq(b.me.id) == 1L }
        assertTrue(c.store.range(b.me.id, 0).single().body.toString(Charsets.ISO_8859_1).contains("tylko dla Ani").not())
        assertEquals(1, c.incoming.size)
        assertEquals(1, a.incoming.size)
        assertEquals("addr-Bartek", a.store.member(b.me.id)!!.address)
    }

    @Test
    fun relayThroughMiddlePhone() {
        val (a, b, c) = listOf("Ania", "Bartek", "Celina").map { Phone(it) }
        link(a, b); link(b, c)
        knowEachOther(a, b, c)
        a.engine.sendText(c.me.id, "sekret")
        until("prywatna przez B") { c.texts(a.me.id) == listOf("sekret") }
        until("potwierdzenie przez B") { Have(c.me.id, a.me.id, 1) in a.store.haves() }
        val jpeg = Random.nextBytes(120_000)
        a.engine.sendPhoto(c.me.id, jpeg, 10, 10, ByteArray(100))
        until("zdjęcie przez B") { c.store.conversation(a.me.id, 1).singleOrNull()?.let { c.blobs.has(it.blobId) } == true }
        val m = c.store.conversation(a.me.id, 1).single()
        assertArrayEquals(jpeg, Crypto.open(m.body.photo!!.key, c.blobs.bytes(m.blobId)))
        assertTrue(b.incoming.isEmpty())
    }

    @Test
    fun offlineQueueIsDeliveredInOrder() {
        val (a, b) = listOf("Ania", "Bartek").map { Phone(it) }
        val cable = link(a, b)
        knowEachOther(a, b)
        cable.cut()
        until("rozłączenie") { a.online.isEmpty() && b.online.isEmpty() }
        repeat(250) { a.engine.sendText(GROUP, "a$it") }
        repeat(30) { b.engine.sendText(a.me.id, "b$it") }
        link(a, b)
        until("kolejka A") { b.texts(GROUP) == List(250) { "a$it" } }
        until("kolejka B") { a.texts(b.me.id) == List(30) { "b$it" } }
        assertEquals(250, b.store.unreadCounts()[GROUP])
        assertTrue(b.store.markRead(GROUP))
        assertNull(b.store.unreadCounts()[GROUP])
    }

    @Test
    fun photoResumesAfterDisconnectAndTextGoesFirst() {
        val (a, b) = listOf("Ania", "Bartek").map { Phone(it) }
        val cable = link(a, b, bytesPerMs = 200)
        knowEachOther(a, b)
        val jpeg = Random.nextBytes(600_000)
        a.engine.sendPhoto(GROUP, jpeg, 10, 10, ByteArray(100), "widok")
        until("wiadomość ze zdjęciem") { b.incoming.size == 1 }
        val id = b.incoming.single().blobId
        until("początek transferu") { b.blobs.partSize(id) > 100_000 }
        a.engine.sendText(GROUP, "pilne")
        until("tekst w trakcie zdjęcia") { "pilne" in b.texts(GROUP) }
        assertFalse("Tekst powinien wyprzedzić zdjęcie", b.blobs.has(id))
        cable.cut()
        until("rozłączenie") { a.online.isEmpty() && b.online.isEmpty() }
        val before = b.blobs.partSize(id)
        assertTrue(before in 100_000 until 600_000)
        // Telefon B uruchamia aplikację ponownie i dokańcza pobieranie.
        b.engine.shutdown()
        b.engine = b.newEngine()
        link(a, b)
        until("całe zdjęcie") { b.blobs.has(id) }
        assertArrayEquals(jpeg, Crypto.open(b.incoming.first().body.photo!!.key, b.blobs.bytes(id)))
        val log = b.logs.last { it.startsWith("Zdjęcie od") }
        assertTrue(log, b.blobs.partSize(id) == 0)
    }

    @Test
    fun simultaneousConnectionsLeaveOne() {
        val (a, b) = listOf("Ania", "Bartek").map { Phone(it) }
        Cable(a, b); Cable(b, a)
        until("połączenie") { a.online.isNotEmpty() && b.online.isNotEmpty() }
        Thread.sleep(500)
        assertEquals(setOf(b.me.id), a.online)
        assertEquals(setOf(a.me.id), b.online)
        a.engine.sendText(GROUP, "jeden raz")
        until("wiadomość") { b.texts(GROUP) == listOf("jeden raz") }
        Thread.sleep(200)
        assertEquals(1, b.incoming.size)
    }

    @Test
    fun strangerIsRejected() {
        val a = Phone("Ania")
        val x = Phone("Obcy", Crypto.randomBytes(32))
        a.engine.sendText(GROUP, "rodzinne")
        val cable = Cable(a, x)
        until("odrzucenie") { cable.errors.size == 2 }
        assertTrue(a.online.isEmpty() && x.online.isEmpty())
        assertEquals(1, x.store.members().size)
        assertTrue(x.texts(GROUP).isEmpty())
    }

    @Test
    fun lastSeenAndLocationReachEveryone() {
        val (a, b, c) = listOf("Ania", "Bartek", "Celina").map { Phone(it) }
        link(b, c)
        val start = System.currentTimeMillis()
        val cable = link(a, b)
        // C nie widzi A bezpośrednio, wie o nim od B.
        until("dostępność przez B") { (c.store.status(a.me.id)?.seen ?: 0) >= start - 1000 }
        a.engine.setLocation(52.2297, 21.0122, 12f, start)
        until("położenie przez B") { c.store.status(a.me.id)?.hasLocation == true }
        assertEquals(Status(a.me.id, 0, start, 52.2297, 21.0122, 12f), c.store.status(a.me.id)!!.copy(seen = 0))
        cable.cut()
        until("rozłączenie") { a.online.isEmpty() && a.me.id !in b.online }
        assertTrue(b.store.status(a.me.id)!!.hasLocation)
        assertTrue(b.store.status(a.me.id)!!.seen in start - 1000..System.currentTimeMillis())
        // Wycofanie zgody poza zasięgiem dociera przy następnym połączeniu.
        a.engine.clearLocation()
        link(a, b)
        until("wycofane położenie") { listOf(b, c).none { it.store.status(a.me.id)!!.hasLocation } }
        assertNull("Nikt nie ustala mojej dostępności za mnie", a.store.status(a.me.id)?.seen?.takeIf { it > 0 })
    }

    @Test
    fun phoneWithVersion13GetsNoUnknownFrames() {
        val a = Phone("Ania")
        a.engine.setLocation(52.0, 21.0, 5f, System.currentTimeMillis())
        until("własne położenie") { a.store.status(a.me.id) != null }
        val old = Identity.create("Stary", family)
        val hello = Frame.Hello(Member(old.id, old.name, old.publicKey, 1)).encode()
        val server = ServerSocket(0)
        val left = Socket("127.0.0.1", server.localPort)
        val right = server.accept()
        server.close()
        thread(isDaemon = true) { runCatching { a.engine.serve(left.getInputStream(), left.getOutputStream(), true, "addr") { left.close() } } }
        val link = SecureLink(right.getInputStream(), right.getOutputStream(), family, false)
        link.handshake()
        link.write(hello.copyOf(hello.size - 4)) // Wersja 1.3 nie wysyła listy funkcji.
        link.write(Frame.Haves(emptyList()).encode())
        val types = CopyOnWriteArrayList<Int>()
        thread(isDaemon = true) { runCatching { while (true) types += link.read()[0].toInt() } }
        until("połączenie") { old.id in a.online }
        a.engine.setLocation(53.0, 22.0, 5f, System.currentTimeMillis() + 1)
        a.engine.sendText(GROUP, "cześć")
        until("wiadomość") { 4 in types }
        assertTrue("$types", types.all { it in 1..11 })
        right.close()
    }

    @Test
    fun databaseFrom13IsUpgraded() {
        val app = RuntimeEnvironment.getApplication()
        val me = Identity.create("Ania")
        // SQLiteOpenHelper na Androidzie 8 nie jest AutoCloseable, stąd close() zamiast use.
        Store(app, me.id, "old.db").let {
            it.mergeMember(Member(me.id, me.name, me.publicKey, 1))
            it.writableDatabase.execSQL("DROP TABLE status")
            it.writableDatabase.version = 1
            it.close()
        }
        Store(app, me.id, "old.db").let {
            assertEquals("Ania", it.member(me.id)!!.name)
            assertEquals(5L, it.mergeStatus(Status("x", seen = 5))!!.seen)
            assertNull(it.mergeStatus(Status("x", seen = 20), seenStep = 30))
            it.close()
        }
    }

    @Test
    fun renameAndInviteReachEveryone() {
        val (a, b, c) = listOf("Ania", "Bartek", "Celina").map { Phone(it) }
        link(a, b); link(b, c)
        knowEachOther(a, b, c)
        a.engine.rename(Identity("Mama", a.me.publicKey, a.me.privateKey, a.me.familyKey))
        until("nowa nazwa") { c.store.member(a.me.id)?.name == "Mama" }
        val invite = Invite.decode(Invite(family, a.store.member(a.me.id)!!).encode())!!
        assertArrayEquals(family, invite.familyKey)
        assertEquals(a.me.id, invite.member.id)
        assertEquals("", invite.phoneName)
        assertEquals("Telefon Ani", Invite.decode(Invite(family, invite.member, "Telefon Ani").encode())!!.phoneName)
        assertNull(Invite.decode("https://example.com"))
        assertNull(Invite.decode("airchat1:abc"))
    }
}
