package bayern.kickner.dirl.crypto

import bayern.kickner.dirl.fromBase64ToByteArray
import bayern.kickner.dirl.secureRandom
import bayern.kickner.dirl.toBase64
import kotlinx.serialization.Serializable
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * One AES-256-GCM ciphertext together with the nonce it was encrypted with, both standard Base64 with padding.
 *
 * @property nonce 12 random bytes, new for every encryption, created by [Aead.seal].
 * @property ct Ciphertext including the 128 bit authentication tag.
 */
@Serializable
data class SealedBox(val nonce: String, val ct: String)

/**
 * Authenticated encryption with AES-256-GCM through the JDK (`AES/GCM/NoPadding`).
 *
 * GCM protects integrity as well as confidentiality: a modified ciphertext or a wrong key makes [open] fail instead
 * of returning garbage. That is what makes a wrong passphrase detectable and keeps someone with write access to the
 * vault from changing a pinned host key in the file. Putting back an older genuine file is not detected, see
 * docs/security.md.
 *
 * Compression stays off on purpose. Compressing before encrypting leaks information through the ciphertext length.
 *
 * A random 96 bit nonce per encryption is safe for up to 2^32 encryptions with one key (the NIST limit). A vault
 * that is rewritten on every change never gets anywhere near that.
 */
object Aead {

    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    /** Length of the authentication tag, appended to the ciphertext by the JDK. */
    private const val TAG_BITS = 128

    /** Length of the random nonce, the size GCM is designed for. */
    private const val NONCE_BYTES = 12

    /** Encrypts [plain] with a fresh random nonce. */
    fun seal(plain: ByteArray, key: SecretKey): SealedBox {
        val nonce = ByteArray(NONCE_BYTES).also(secureRandom::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
        return SealedBox(nonce.toBase64(), cipher.doFinal(plain).toBase64())
    }

    /** Decrypts [box]. Fails on a wrong key or any modification of nonce or ciphertext. */
    fun open(box: SealedBox, key: SecretKey): Result<ByteArray> = runCatching {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, box.nonce.fromBase64ToByteArray()))
        cipher.doFinal(box.ct.fromBase64ToByteArray())
    }

    /** Generates a new random 256 bit data encryption key. */
    fun generateKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256, secureRandom) }.generateKey()

    /**
     * Wraps raw key bytes as an AES key. [SecretKeySpec] copies the array, so the caller can and should wipe its
     * own copy afterwards. The copy inside the key object cannot be wiped, `destroy()` is not implemented by the JDK.
     */
    fun keyOf(bytes: ByteArray): SecretKey = SecretKeySpec(bytes, "AES")
}
