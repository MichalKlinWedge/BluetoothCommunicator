package pl.family.airchat.core

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/**
 * Synchronizacja wiadomości i zdjęć między telefonami. Nie wie nic o Bluetooth: dostaje strumienie.
 * Cały stan jest zmieniany na jednym wątku ([exec]).
 */
class Engine(
    @Volatile var me: Identity,
    private val store: Store,
    private val blobs: BlobStore,
    private val listener: Listener,
    private val forwardDelayMs: Long = 400,
    private val relayDelayMs: Long = 3000,
) {
    interface Listener {
        fun onChanged() {}
        fun onOnline(ids: Set<String>) {}
        fun onIncoming(message: ChatMessage) {}
        /** percent = null oznacza koniec transferu. */
        fun onTransfer(blobId: String, percent: Int?) {}
        fun onLog(text: String) {}
    }

    private inner class Peer(
        val member: Member,
        val link: SecureLink,
        val initiator: Boolean,
        val address: String,
        val features: Int,
        val closer: () -> Unit,
    ) {
        val id = member.id
        val out = Outbox(blobs) { blob, percent -> listener.onTransfer(blob, percent) }
        /** Ostatni numer każdego autora, który druga strona już ma albo właśnie dostaje. */
        val sent = HashMap<String, Long>()
        var ready = false
        var lastChunk = now()
        @Volatile var lastRx = now()
        @Volatile var closed = false

        fun close() {
            if (closed) return
            closed = true
            out.close()
            runCatching(closer)
        }
    }

    private class Wanted(val size: Int, var relay: Boolean) {
        var source: Peer? = null
        var since = 0L
        var started = 0L
        var startOffset = 0
    }

    private val exec = Executors.newSingleThreadScheduledExecutor { Thread(it, "engine").apply { isDaemon = true } }
    private val peers = LinkedHashMap<String, Peer>()
    private val wanted = LinkedHashMap<String, Wanted>()
    private val demand = HashMap<String, MutableSet<Peer>>()

    private var seenSaved = now()

    @Volatile var onlineAddresses: Set<String> = emptySet(); private set
    /** Trwa pobieranie zdjęcia, więc warto nie zajmować radia szukaniem nieobecnych. */
    @Volatile var busy = false; private set

    init {
        store.mergeMember(self(1))
        post { store.photoBlobs().forEach { (id, size) -> want(id, size, relay = false) } }
        exec.scheduleWithFixedDelay({ guarded(::tick) }, 5, 5, TimeUnit.SECONDS)
    }

    // --- API dla interfejsu ---

    fun sendText(to: String, text: String) = post { append(to, Body(text.take(MAX_TEXT)), "", 0) }

    fun sendPhoto(to: String, jpeg: ByteArray, width: Int, height: Int, thumb: ByteArray, caption: String = "") = post {
        val key = Crypto.randomBytes(32)
        val sealed = Crypto.seal(key, jpeg)
        val id = blobs.put(sealed)
        append(to, Body(caption.take(MAX_TEXT), Photo(key, width, height, thumb)), id, sealed.size)
    }

    fun rename(identity: Identity) = post {
        me = identity
        store.mergeMember(self(System.currentTimeMillis()))?.let { broadcast(Frame.Members(listOf(it))) }
        listener.onChanged()
    }

    /** Dodaje osobę z zeskanowanego kodu, zanim dojdzie do pierwszego połączenia. */
    fun addMember(member: Member) = post { mergeMembers(listOf(member), null) }

    /** Położenie tego telefonu z chwili [ts]. */
    fun setLocation(lat: Double, lon: Double, accuracy: Float, ts: Long) = post { publishLocation(Status(me.id, 0, ts, lat, lon, accuracy)) }

    /** Usuwa moje położenie z tego telefonu i, przy najbliższym połączeniu, z pozostałych. */
    fun clearLocation() = post {
        val old = store.status(me.id)
        // Późniejszy numer niż ostatnie położenie, nawet gdy zegar się cofnął.
        if (old != null && old.hasLocation) publishLocation(Status(me.id, 0, maxOf(System.currentTimeMillis(), old.locTs + 1)))
    }

    fun disconnectAll() = post { peers.values.toList().forEach { it.close() } }

    fun shutdown() {
        disconnectAll()
        exec.shutdown()
    }

    /**
     * Obsługuje połączenie do jego zamknięcia (blokuje wątek wywołujący).
     * Rzuca [IOException], jeśli nie udało się rozpoznać członka rodziny.
     */
    fun serve(input: InputStream, output: OutputStream, initiator: Boolean, address: String, closer: () -> Unit) {
        val guard = exec.schedule({ runCatching(closer) }, HANDSHAKE_S, TimeUnit.SECONDS)
        val peer = try {
            val link = SecureLink(input, output, me.familyKey, initiator)
            link.handshake()
            link.write(Frame.Hello(store.member(me.id)!!).encode())
            val hello = Frame.decode(link.read()) as? Frame.Hello ?: throw IOException("Brak powitania")
            if (hello.member.id == me.id) throw IOException("Połączenie z samym sobą")
            Peer(hello.member, link, initiator, address, hello.features, closer)
        } catch (e: Exception) {
            runCatching(closer)
            throw e as? IOException ?: IOException(e)
        } finally {
            guard.cancel(false)
        }
        Thread({ writeLoop(peer) }, "tx-${peer.member.name}").apply { isDaemon = true }.start()
        post { connected(peer) }
        try {
            while (!peer.closed) {
                val frame = Frame.decode(peer.link.read())
                peer.lastRx = now()
                post { if (!peer.closed) onFrame(peer, frame) }
            }
        } catch (e: Exception) {
            if (!peer.closed) listener.onLog("${peer.member.name}: ${e.message ?: "połączenie zerwane"}")
        } finally {
            peer.close()
            post { disconnected(peer) }
        }
    }

    private fun writeLoop(peer: Peer) {
        try {
            while (true) peer.link.write((peer.out.take() ?: return).encode())
        } catch (_: Exception) {
            peer.close()
        }
    }

    // --- Połączenia ---

    private fun connected(peer: Peer) {
        if (peer.closed) return
        val old = peers[peer.id]
        if (old != null && !old.closed) {
            // Oba telefony połączyły się naraz: zostaje połączenie rozpoczęte przez mniejszy identyfikator.
            val preferred = if (peer.initiator) me.id < peer.id else peer.id < me.id
            if (old.initiator != peer.initiator && !preferred) return peer.close()
            old.close()
        }
        peers[peer.id] = peer
        old?.let(::forget)
        markSeen(listOf(peer), except = peer)
        publishOnline()
        listener.onLog("Połączono: ${peer.member.name}")
        peer.out.add(Frame.Members(store.members()))
        peer.out.add(Frame.Haves(store.haves()))
        sendStatuses(peer, store.statuses())
        wanted.forEach { (id, w) -> peer.out.add(Frame.Want(id, w.size)) }
        val known = store.member(peer.id)?.address == peer.address
        mergeMembers(
            listOf(
                if (peer.address.isEmpty() || known) peer.member
                else peer.member.copy(address = peer.address, addressTs = System.currentTimeMillis())
            ),
            null,
        )
    }

    private fun disconnected(peer: Peer) {
        if (peers[peer.id] !== peer) return
        peers.remove(peer.id)
        forget(peer)
        markSeen(listOf(peer))
        publishOnline()
        listener.onLog("Rozłączono: ${peer.member.name}")
    }

    private fun forget(peer: Peer) {
        demand.values.forEach { it.remove(peer) }
        wanted.filterValues { it.source === peer }.keys.toList().forEach(::lookAgain)
        dropUnneededRelays()
    }

    private fun publishOnline() {
        onlineAddresses = peers.values.mapTo(HashSet()) { it.address }
        listener.onOnline(peers.keys.toSet())
    }

    // --- Ostatnia dostępność i położenie ---

    /** Zapisuje, kiedy ostatnio odezwały się podane telefony, i mówi o tym pozostałym. */
    private fun markSeen(list: Collection<Peer>, except: Peer? = null) {
        val changed = list.mapNotNull { store.mergeStatus(Status(it.id, seen = System.currentTimeMillis() - (now() - it.lastRx))) }
        publishStatuses(changed, except)
    }

    private fun onStatuses(peer: Peer, list: List<Status>) {
        val now = System.currentTimeMillis()
        // Zegar innego telefonu może się spieszyć. Krok ogranicza krążenie prawie takich samych czasów między telefonami.
        val changed = list.filter { it.id != me.id }.mapNotNull { store.mergeStatus(it.copy(seen = minOf(it.seen, now)), SEEN_STEP_MS) }
        publishStatuses(changed, except = peer)
    }

    private fun publishLocation(s: Status) = publishStatuses(listOfNotNull(store.mergeStatus(s)))

    private fun publishStatuses(changed: List<Status>, except: Peer? = null) {
        if (changed.isEmpty()) return
        peers.values.forEach { if (it !== except) sendStatuses(it, changed) }
        listener.onChanged()
    }

    private fun sendStatuses(peer: Peer, list: List<Status>) {
        if (list.isNotEmpty() && peer.features and Frame.FEATURE_STATUS != 0) peer.out.add(Frame.Statuses(list))
    }

    private fun tick() {
        val now = now()
        if (now - seenSaved >= SEEN_EVERY_MS) {
            seenSaved = now
            markSeen(peers.values)
        }
        peers.values.toList().forEach {
            if (now - it.lastRx > DEAD_MS) it.close() else it.out.add(Frame.Ping)
        }
        wanted.filterValues { w -> w.source?.let { now - maxOf(w.since, it.lastChunk) > STALL_MS } == true }
            .keys.toList().forEach(::lookAgain)
    }

    // --- Ramki ---

    private fun onFrame(peer: Peer, f: Frame) {
        when (f) {
            is Frame.Hello, Frame.Pong -> Unit
            Frame.Ping -> peer.out.add(Frame.Pong)
            is Frame.Members -> mergeMembers(f.list, peer)
            is Frame.Haves -> onHaves(peer, f.list)
            is Frame.Statuses -> onStatuses(peer, f.list)
            is Frame.Msg -> onMessage(peer, f.env)
            is Frame.Want -> onWant(peer, f.id, f.size)
            is Frame.Unwant -> {
                demand[f.id]?.remove(peer)
                peer.out.cancelBlob(f.id)
                dropUnneededRelays()
            }
            is Frame.Offer -> onOffer(peer, f.id)
            is Frame.Get -> {
                demand[f.id]?.remove(peer)
                peer.out.addBlob(f.id, f.offset)
            }
            is Frame.Chunk -> onChunk(peer, f)
        }
    }

    private fun mergeMembers(list: List<Member>, from: Peer?) {
        val changed = list.mapNotNull(store::mergeMember)
        if (changed.isEmpty()) return
        changed.forEach { m ->
            store.undecoded(m.id).forEach { env ->
                decrypt(env)?.let {
                    store.setPlain(env.author, env.seq, it)
                    announce(env, it)
                }
            }
        }
        broadcast(Frame.Members(changed), except = from)
        listener.onChanged()
    }

    private fun onHaves(peer: Peer, list: List<Have>) {
        list.forEach { if (it.device == peer.id) peer.sent.merge(it.author, it.seq, ::maxOf) }
        val fresh = store.mergeHaves(list.filter { it.device != me.id })
        if (fresh.isNotEmpty()) {
            broadcast(Frame.Haves(fresh), except = peer)
            if (fresh.any { it.author == me.id }) listener.onChanged()
        }
        if (!peer.ready) {
            peer.ready = true
            pump(peer)
        }
    }

    private fun onMessage(peer: Peer, env: Envelope) {
        peer.sent.merge(env.author, env.seq, ::maxOf)
        if (env.author == me.id || env.seq != store.maxSeq(env.author) + 1) return
        val plain = decrypt(env)
        store.insert(env, plain)
        confirm(env)
        if (env.blobId.isNotEmpty() && (env.to == GROUP || env.to == me.id)) want(env.blobId, env.blobSize, relay = false)
        if (plain != null) announce(env, plain)
        listener.onChanged()
        // Chwila zwłoki: jeśli inni dostali to samo bezpośrednio, ich potwierdzenie oszczędzi powtórkę.
        later(forwardDelayMs) { peers.values.forEach(::pump) }
    }

    private fun announce(env: Envelope, plain: ByteArray) =
        listener.onIncoming(ChatMessage(env.author, env.seq, env.to, env.wallTs, env.blobId, Body.decode(plain)))

    private fun confirm(env: Envelope) {
        val have = listOf(Have(me.id, env.author, env.seq))
        store.mergeHaves(have)
        broadcast(Frame.Haves(have))
    }

    /** Dosyła wszystko, czego druga strona jeszcze nie ma. */
    private fun pump(peer: Peer) {
        if (!peer.ready || peer.closed) return
        for (author in store.authors()) {
            if (author == peer.id) continue
            while (true) {
                val batch = store.range(author, peer.sent[author] ?: 0)
                if (batch.isEmpty()) break
                batch.forEach { peer.out.add(Frame.Msg(it)) }
                peer.sent[author] = batch.last().seq
            }
        }
    }

    private fun append(to: String, body: Body, blobId: String, blobSize: Int) {
        val now = System.currentTimeMillis()
        val plain = body.encode()
        // sortTs nigdy się nie cofa, nawet gdy zegary telefonów się różnią.
        val sortTs = maxOf(now, store.maxSortTs() + 1)
        val open = Envelope(me.id, store.maxSeq(me.id) + 1, to, sortTs, now, blobId, blobSize, plain)
        val env = if (to == GROUP) open else {
            val key = pairKey(to) ?: error("Nieznany odbiorca")
            Envelope(me.id, open.seq, to, sortTs, now, blobId, blobSize, Crypto.seal(key, plain, open.aad()))
        }
        store.insert(env, plain)
        confirm(env)
        peers.values.forEach(::pump)
        listener.onChanged()
    }

    private fun decrypt(env: Envelope): ByteArray? = when (env.to) {
        GROUP -> env.body
        me.id -> runCatching { Crypto.open(pairKey(env.author)!!, env.body, env.aad()) }.getOrNull()
        else -> null
    }?.takeIf { runCatching { Body.decode(it) }.isSuccess }

    private fun pairKey(other: String): ByteArray? = store.member(other)?.let {
        val info = listOf(me.id, other).sorted().joinToString("|")
        Crypto.hkdf(Crypto.agree(me.privateKey, it.publicKey), "airchat".toByteArray(), info)
    }

    // --- Zdjęcia ---

    private fun want(id: String, size: Int, relay: Boolean) {
        if (blobs.has(id) || size !in 1..MAX_BLOB) return
        val old = wanted[id]
        if (old != null) {
            if (!relay) old.relay = false
            return
        }
        wanted[id] = Wanted(size, relay)
        broadcast(Frame.Want(id, size))
    }

    private fun lookAgain(id: String) {
        val w = wanted[id] ?: return
        w.source?.takeIf { !it.closed }?.out?.add(Frame.Unwant(id))
        w.source = null
        updateBusy()
        listener.onTransfer(id, null)
        broadcast(Frame.Want(id, w.size))
    }

    private fun onWant(peer: Peer, id: String, size: Int) {
        if (blobs.has(id)) return peer.out.add(Frame.Offer(id))
        demand.getOrPut(id) { HashSet() }.add(peer)
        // Pobieram cudze zdjęcie dopiero, gdy pytający nie znalazł go bezpośrednio.
        later(relayDelayMs) { if (demand[id]?.contains(peer) == true) want(id, size, relay = true) }
    }

    private fun onOffer(peer: Peer, id: String) {
        val w = wanted[id] ?: return peer.out.add(Frame.Unwant(id))
        if (w.source != null) return
        w.source = peer
        w.since = now()
        w.started = 0
        updateBusy()
        broadcast(Frame.Unwant(id), except = peer)
        if (blobs.partSize(id) >= w.size) blobs.dropPart(id)
        peer.out.add(Frame.Get(id, blobs.partSize(id)))
    }

    private fun onChunk(peer: Peer, f: Frame.Chunk) {
        peer.lastChunk = now()
        val w = wanted[f.id]
        if (w == null || w.source !== peer) return
        val have = blobs.partSize(f.id)
        val total = have + f.data.size
        if (f.offset != have || f.data.isEmpty() || total > w.size) return
        if (w.started == 0L) {
            w.started = now()
            w.startOffset = total
        }
        blobs.append(f.id, f.data)
        if (total < w.size) return listener.onTransfer(f.id, (total * 100L / w.size).toInt())
        if (!blobs.finish(f.id)) return lookAgain(f.id)
        wanted.remove(f.id)
        updateBusy()
        val ms = now() - w.started
        val speed = if (ms > 0 && total > w.startOffset) ", ${(total - w.startOffset) * 1000L / 1024 / ms} KB/s" else ""
        listener.onLog("Zdjęcie od ${peer.member.name}: ${total / 1024} KB$speed")
        listener.onTransfer(f.id, null)
        listener.onChanged()
        demand.remove(f.id)?.forEach { it.out.add(Frame.Offer(f.id)) }
    }

    /** Porzuca cudze zdjęcia, na które nikt już nie czeka. */
    private fun dropUnneededRelays() {
        wanted.filter { (id, w) -> w.relay && demand[id].isNullOrEmpty() }.keys.forEach { id ->
            wanted.remove(id)
            broadcast(Frame.Unwant(id))
        }
        updateBusy()
    }

    private fun updateBusy() { busy = wanted.values.any { it.source != null } }

    // --- Pomocnicze ---

    private fun self(nameTs: Long) = Member(me.id, me.name, me.publicKey, nameTs)

    private fun broadcast(frame: Frame, except: Peer? = null) =
        peers.values.forEach { if (it !== except) it.out.add(frame) }

    private fun now() = System.nanoTime() / 1_000_000

    private fun post(block: () -> Unit) {
        try { exec.execute { guarded(block) } } catch (_: RejectedExecutionException) {}
    }

    private fun later(ms: Long, block: () -> Unit) {
        try { exec.schedule({ guarded(block) }, ms, TimeUnit.MILLISECONDS) } catch (_: RejectedExecutionException) {}
    }

    private fun guarded(block: () -> Unit) = try { block() } catch (e: Exception) { listener.onLog("Błąd: $e") }

    private companion object {
        const val HANDSHAKE_S = 15L
        const val DEAD_MS = 40_000L
        const val STALL_MS = 30_000L
        const val SEEN_EVERY_MS = 60_000L
        const val SEEN_STEP_MS = 30_000L
        const val MAX_TEXT = 4000
        const val MAX_BLOB = 8 * 1024 * 1024
    }
}
