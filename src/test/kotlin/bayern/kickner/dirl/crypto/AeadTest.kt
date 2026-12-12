package bayern.kickner.dirl.crypto

import bayern.kickner.dirl.fromBase64ToByteArray
import bayern.kickner.dirl.toBase64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The building blocks of the vault encryption on their own. The vault tests cover them only through a whole vault,
 * `VaultFixtureTest` keeps the derived keys and the format stable across versions.
 */
class AeadTest {
    private val plain = "hosts, keys and snippets".encodeToByteArray()

    /** Cheap parameters, the bounds allow them and the tests stay fast. */
    private fun params(salt: ByteArray = ByteArray(16) { it.toByte() }) = KdfParams(memKiB = 8, iterations = 1, salt = salt.toBase64())

    @Test
    fun `every seal of the same text uses a new nonce`() {
        val key = Aead.generateKey()
        val boxes = List(200) { Aead.seal(plain, key) }
        assertEquals(200, boxes.map { it.nonce }.toSet().size, "a repeated nonce breaks GCM")
        assertEquals(200, boxes.map { it.ct }.toSet().size, "the same text never gives the same ciphertext")
        assertTrue(boxes.all { it.nonce.fromBase64ToByteArray().size == 12 })
        boxes.forEach { assertContentEquals(plain, Aead.open(it, key).getOrThrow()) }
    }

    @Test
    fun `the ciphertext is as long as the text plus the tag, nothing is compressed`() {
        val key = Aead.generateKey()
        listOf(0, 1, 1000).forEach { size ->
            val text = ByteArray(size) { 'a'.code.toByte() }
            assertEquals(size + 16, Aead.seal(text, key).ct.fromBase64ToByteArray().size, "$size bytes")
        }
    }

    @Test
    fun `a wrong key or a changed nonce or ciphertext does not open the box`() {
        val key = Aead.generateKey()
        val box = Aead.seal(plain, key)
        assertTrue(Aead.open(box, Aead.generateKey()).isFailure, "wrong key")

        val nonce = box.nonce.fromBase64ToByteArray().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertTrue(Aead.open(box.copy(nonce = nonce.toBase64()), key).isFailure, "changed nonce")

        val ct = box.ct.fromBase64ToByteArray()
        ct.indices.forEach { i ->
            val changed = ct.copyOf().also { it[i] = (it[i].toInt() xor 0x80).toByte() }
            assertTrue(Aead.open(box.copy(ct = changed.toBase64()), key).isFailure, "changed byte $i")
        }
        assertTrue(Aead.open(box.copy(ct = ct.copyOf(ct.size - 1).toBase64()), key).isFailure, "cut tag")
        assertContentEquals(plain, Aead.open(box, key).getOrThrow(), "the original still opens")
    }

    @Test
    fun `the same passphrase and parameters derive the same key, another salt or passphrase another one`() {
        val kek = deriveKek("correct horse battery staple".toCharArray(), params())
        assertEquals(32, kek.size)
        assertContentEquals(kek, deriveKek("correct horse battery staple".toCharArray(), params()))
        assertFalse(kek.contentEquals(deriveKek("correct horse battery staplf".toCharArray(), params())))
        assertFalse(kek.contentEquals(deriveKek("correct horse battery staple".toCharArray(), params(ByteArray(16) { 7 }))))
        assertFalse(kek.contentEquals(deriveKek("correct horse battery staple".toCharArray(), params().copy(iterations = 2))))
    }

    @Test
    fun `fresh parameters get a new salt each time`() {
        val salts = List(20) { KdfParams.generate().salt }
        assertEquals(20, salts.toSet().size)
        assertTrue(salts.all { it.fromBase64ToByteArray().size == 16 })
        assertEquals(null, KdfParams.generate().problem(), "the defaults are within the bounds")
    }

    @Test
    fun `parameters outside the bounds derive nothing`() {
        listOf(
            params().copy(alg = "argon2i"),
            params().copy(memKiB = KdfParams.MAX_MEM_KIB + 1),
            params().copy(iterations = KdfParams.MAX_ITERATIONS + 1),
            params().copy(parallelism = KdfParams.MAX_PARALLELISM + 1),
            params(ByteArray(4)),
            params().copy(salt = "not base64!"),
        ).forEach { bad ->
            assertFailsWith<IllegalArgumentException>(bad.toString()) { deriveKek("passphrase".toCharArray(), bad) }
        }
    }
}
