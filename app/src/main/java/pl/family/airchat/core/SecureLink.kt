package pl.family.airchat.core

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import javax.crypto.Cipher

/**
 * Szyfrowany strumień ramek. Klucze powstają z klucza rodziny i losowych wartości obu stron,
 * więc telefon spoza rodziny nie odczyta ani nie wyśle żadnej ramki.
 */
class SecureLink(
    input: InputStream,
    output: OutputStream,
    private val familyKey: ByteArray,
    private val initiator: Boolean,
) {
    private val inp = DataInputStream(input.buffered(32 * 1024))
    private val out = DataOutputStream(output.buffered(32 * 1024))
    private lateinit var txKey: ByteArray
    private lateinit var rxKey: ByteArray
    private var txCount = 0L
    private var rxCount = 0L

    fun handshake() {
        val mine = Crypto.randomBytes(16)
        out.write(MAGIC); out.write(mine); out.flush()
        val magic = ByteArray(MAGIC.size).also(inp::readFully)
        if (!magic.contentEquals(MAGIC)) throw IOException("To nie jest Rodzinny Czat")
        val theirs = ByteArray(16).also(inp::readFully)
        val salt = if (initiator) mine + theirs else theirs + mine
        val a = Crypto.hkdf(familyKey, salt, "initiator")
        val b = Crypto.hkdf(familyKey, salt, "responder")
        txKey = if (initiator) a else b
        rxKey = if (initiator) b else a
    }

    fun write(frame: ByteArray) {
        val sealed = Crypto.gcm(Cipher.ENCRYPT_MODE, txKey, nonce(txCount++), EMPTY).doFinal(frame)
        out.writeInt(sealed.size); out.write(sealed); out.flush()
    }

    fun read(): ByteArray {
        val size = inp.readInt()
        if (size !in 16..MAX_FRAME) throw IOException("Zły rozmiar ramki")
        val sealed = ByteArray(size).also(inp::readFully)
        return try {
            Crypto.gcm(Cipher.DECRYPT_MODE, rxKey, nonce(rxCount++), EMPTY).doFinal(sealed)
        } catch (e: GeneralSecurityException) {
            throw IOException("Inny klucz rodziny lub uszkodzone dane", e)
        }
    }

    private fun nonce(n: Long) = ByteArray(12).also { for (i in 0..7) it[11 - i] = (n shr (8 * i)).toByte() }

    private companion object {
        val MAGIC = "RCZ1".toByteArray()
        val EMPTY = ByteArray(0)
        const val MAX_FRAME = 1024 * 1024
    }
}
