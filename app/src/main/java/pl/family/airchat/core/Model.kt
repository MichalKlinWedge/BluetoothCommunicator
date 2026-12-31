package pl.family.airchat.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/** Adres rozmowy grupowej. */
const val GROUP = "*"

class Identity(
    val name: String,
    val publicKey: ByteArray,
    val privateKey: ByteArray,
    val familyKey: ByteArray,
) {
    val id: String = Crypto.idOf(publicKey)

    companion object {
        fun create(name: String, familyKey: ByteArray = Crypto.randomBytes(32)): Identity {
            val pair = Crypto.newKeyPair()
            return Identity(name, pair.public.encoded, pair.private.encoded, familyKey)
        }
    }
}

/** [address] to adres Bluetooth, który poznaje dopiero druga strona połączenia. */
data class Member(
    val id: String,
    val name: String,
    val publicKey: ByteArray,
    val nameTs: Long,
    val address: String = "",
    val addressTs: Long = 0,
) {
    override fun equals(other: Any?) = other is Member && id == other.id && name == other.name &&
        nameTs == other.nameTs && address == other.address && addressTs == other.addressTs
    override fun hashCode() = id.hashCode()
}

/** Wiadomość w postaci przesyłanej; [body] rozmowy prywatnej jest zaszyfrowane dla odbiorcy. */
class Envelope(
    val author: String,
    val seq: Long,
    val to: String,
    val sortTs: Long,
    val wallTs: Long,
    val blobId: String,
    val blobSize: Int,
    val body: ByteArray,
) {
    fun aad(): ByteArray = "$author|$seq|$to|$sortTs|$wallTs|$blobId|$blobSize".toByteArray()
}

class Photo(val key: ByteArray, val width: Int, val height: Int, val thumb: ByteArray)

class Body(val text: String, val photo: Photo? = null) {
    fun encode(): ByteArray = bytes {
        writeBoolean(photo != null)
        writeUTF(text)
        photo?.let { blob(it.key); writeInt(it.width); writeInt(it.height); blob(it.thumb) }
    }

    companion object {
        fun decode(data: ByteArray): Body = DataInputStream(ByteArrayInputStream(data)).run {
            val hasPhoto = readBoolean()
            Body(readUTF(), if (hasPhoto) Photo(blob(), readInt(), readInt(), blob()) else null)
        }
    }
}

/** Wiadomość widoczna w rozmowie. */
class ChatMessage(
    val author: String,
    val seq: Long,
    val to: String,
    val wallTs: Long,
    val blobId: String,
    val body: Body,
) {
    val key get() = "$author:$seq"
    fun conversation(me: String) = when {
        to == GROUP -> GROUP
        author == me -> to
        else -> author
    }
}

/** Potwierdzenie: [device] ma wszystkie wiadomości [author] do numeru [seq] włącznie. */
data class Have(val device: String, val author: String, val seq: Long)

/**
 * Kiedy telefon [id] był ostatnio w zasięgu kogoś z rodziny i gdzie był według GPS.
 * [seen] ustala ten, kto miał z nim połączenie; położenie podaje wyłącznie sam telefon.
 * [locTs] bez współrzędnych oznacza, że właściciel wycofał udostępnianie.
 */
data class Status(
    val id: String,
    val seen: Long = 0,
    val locTs: Long = 0,
    val lat: Double = Double.NaN,
    val lon: Double = Double.NaN,
    val accuracy: Float = 0f,
) {
    val hasLocation get() = !lat.isNaN() && !lon.isNaN()
}

/** Kod QR zaproszenia. [phoneName] to nazwa Bluetooth, po której nowy telefon znajdzie zapraszający. */
class Invite(val familyKey: ByteArray, val member: Member, val phoneName: String = "") {
    fun encode() = PREFIX + Crypto.b64(bytes { write(familyKey); member(member); writeUTF(phoneName) })

    companion object {
        private const val PREFIX = "airchat1:"
        fun decode(text: String): Invite? = runCatching {
            require(text.startsWith(PREFIX))
            DataInputStream(ByteArrayInputStream(Crypto.unb64(text.removePrefix(PREFIX)))).run {
                // Kody z wersji 1.0 nie mają nazwy telefonu.
                Invite(ByteArray(32).also(::readFully), member(), if (available() > 0) readUTF() else "")
            }
        }.getOrNull()
    }
}

internal fun bytes(write: DataOutputStream.() -> Unit): ByteArray =
    ByteArrayOutputStream().also { DataOutputStream(it).write() }.toByteArray()

internal fun DataOutputStream.blob(data: ByteArray) { writeInt(data.size); write(data) }

internal fun DataInputStream.blob(): ByteArray {
    val size = readInt()
    require(size in 0..available()) { "Zły rozmiar pola: $size" }
    return ByteArray(size).also(::readFully)
}

internal fun DataOutputStream.member(m: Member) {
    writeUTF(m.name); blob(m.publicKey); writeLong(m.nameTs); writeUTF(m.address); writeLong(m.addressTs)
}

internal fun DataInputStream.member(): Member {
    val name = readUTF()
    val key = blob()
    return Member(Crypto.idOf(key), name, key, readLong(), readUTF(), readLong())
}
