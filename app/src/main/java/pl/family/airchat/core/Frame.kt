package pl.family.airchat.core

import java.io.ByteArrayInputStream
import java.io.DataInputStream

/** Ramki protokołu. Każda jest szyfrowana przez [SecureLink]. */
sealed interface Frame {
    /** [features] mówi, które nowsze ramki rozumie nadawca; wersje do 1.3 go nie wysyłają i zrywają połączenie po nieznanej ramce. */
    class Hello(val member: Member, val features: Int = FEATURE_STATUS) : Frame
    class Members(val list: List<Member>) : Frame
    class Haves(val list: List<Have>) : Frame
    class Msg(val env: Envelope) : Frame
    /** Szukam zdjęcia / już nie szukam / mam je / wyślij od [Get.offset] / fragment. */
    class Want(val id: String, val size: Int) : Frame
    class Unwant(val id: String) : Frame
    class Offer(val id: String) : Frame
    class Get(val id: String, val offset: Int) : Frame
    class Chunk(val id: String, val offset: Int, val data: ByteArray) : Frame
    data object Ping : Frame
    data object Pong : Frame
    /** Tylko do telefonów z [FEATURE_STATUS]. */
    class Statuses(val list: List<Status>) : Frame

    fun encode(): ByteArray = bytes {
        when (val f = this@Frame) {
            is Hello -> { writeByte(1); member(f.member); writeInt(f.features) }
            is Members -> { writeByte(2); writeInt(f.list.size); f.list.forEach { member(it) } }
            is Haves -> {
                writeByte(3); writeInt(f.list.size)
                f.list.forEach { writeUTF(it.device); writeUTF(it.author); writeLong(it.seq) }
            }
            is Msg -> {
                val e = f.env
                writeByte(4); writeUTF(e.author); writeLong(e.seq); writeUTF(e.to); writeLong(e.sortTs)
                writeLong(e.wallTs); writeUTF(e.blobId); writeInt(e.blobSize); blob(e.body)
            }
            is Want -> { writeByte(5); writeUTF(f.id); writeInt(f.size) }
            is Unwant -> { writeByte(6); writeUTF(f.id) }
            is Offer -> { writeByte(7); writeUTF(f.id) }
            is Get -> { writeByte(8); writeUTF(f.id); writeInt(f.offset) }
            is Chunk -> { writeByte(9); writeUTF(f.id); writeInt(f.offset); blob(f.data) }
            Ping -> writeByte(10)
            Pong -> writeByte(11)
            is Statuses -> {
                writeByte(12); writeInt(f.list.size)
                f.list.forEach {
                    writeUTF(it.id); writeLong(it.seen); writeLong(it.locTs)
                    writeDouble(it.lat); writeDouble(it.lon); writeFloat(it.accuracy)
                }
            }
        }
    }

    companion object {
        const val FEATURE_STATUS = 1

        fun decode(data: ByteArray): Frame = DataInputStream(ByteArrayInputStream(data)).run {
            when (val type = readByte().toInt()) {
                1 -> Hello(member(), if (available() >= 4) readInt() else 0)
                2 -> Members(List(count()) { member() })
                3 -> Haves(List(count()) { Have(readUTF(), readUTF(), readLong()) })
                4 -> Msg(
                    Envelope(readUTF(), readLong(), readUTF(), readLong(), readLong(), optionalId(), readInt(), blob())
                )
                5 -> Want(blobId(), readInt())
                6 -> Unwant(blobId())
                7 -> Offer(blobId())
                8 -> Get(blobId(), readInt())
                9 -> Chunk(blobId(), readInt(), blob())
                10 -> Ping
                11 -> Pong
                12 -> Statuses(List(count()) { status() })
                else -> error("Nieznana ramka $type")
            }
        }

        private val ID = Regex("[0-9a-f]{64}")

        // Identyfikator staje się nazwą pliku, stąd ścisła kontrola.
        private fun DataInputStream.blobId() = readUTF().also { require(ID.matches(it)) { "Zły identyfikator" } }
        private fun DataInputStream.optionalId() = readUTF().also { require(it.isEmpty() || ID.matches(it)) }
        private fun DataInputStream.status() =
            Status(readUTF(), readLong(), readLong(), readDouble(), readDouble(), readFloat()).also {
                require(!it.hasLocation || it.lat in -90.0..90.0 && it.lon in -180.0..180.0) { "Złe położenie" }
            }
        private fun DataInputStream.count() = readInt().also { require(it in 0..10_000) }
    }
}
