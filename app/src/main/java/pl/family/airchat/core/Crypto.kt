package pl.family.airchat.core

import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** ECDH P-256 (dostępne na każdym Androidzie 10+), HKDF-SHA256 i AES-256-GCM. */
object Crypto {
    private const val NONCE = 12
    private val random = SecureRandom()

    fun randomBytes(n: Int) = ByteArray(n).also(random::nextBytes)

    fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)

    /** HKDF z jednym blokiem wyjścia (32 bajty). */
    fun hkdf(secret: ByteArray, salt: ByteArray, info: String): ByteArray =
        hmac(hmac(salt, secret), info.toByteArray() + 1)

    fun seal(key: ByteArray, plain: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray {
        val nonce = randomBytes(NONCE)
        return nonce + gcm(Cipher.ENCRYPT_MODE, key, nonce, aad).doFinal(plain)
    }

    fun open(key: ByteArray, sealed: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray {
        require(sealed.size > NONCE)
        return gcm(Cipher.DECRYPT_MODE, key, sealed.copyOf(NONCE), aad)
            .doFinal(sealed, NONCE, sealed.size - NONCE)
    }

    fun gcm(mode: Int, key: ByteArray, nonce: ByteArray, aad: ByteArray): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            if (aad.isNotEmpty()) updateAAD(aad)
        }

    fun newKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    fun agree(privateKey: ByteArray, publicKey: ByteArray): ByteArray {
        val factory = KeyFactory.getInstance("EC")
        return KeyAgreement.getInstance("ECDH").run {
            init(factory.generatePrivate(PKCS8EncodedKeySpec(privateKey)))
            doPhase(factory.generatePublic(X509EncodedKeySpec(publicKey)), true)
            generateSecret()
        }
    }

    /** Identyfikator wynika z klucza publicznego, więc nie da się go podmienić. */
    fun idOf(publicKey: ByteArray): String = b64(sha256(publicKey).copyOf(12))

    fun b64(data: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(data)
    fun unb64(text: String): ByteArray = Base64.getUrlDecoder().decode(text)
    fun hex(data: ByteArray): String = data.joinToString("") { "%02x".format(it) }
}
