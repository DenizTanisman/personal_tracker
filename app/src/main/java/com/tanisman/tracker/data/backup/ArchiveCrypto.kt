package com.tanisman.tracker.data.backup

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.CipherOutputStream
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * The backup archive format (M2.2).
 *
 * ```
 * MAGIC(8) | version(1) | rounds(4) | salt(16) | nonce(12) | ciphertext | tag(16)
 * ```
 *
 * AES-256-GCM, key derived with PBKDF2-HMAC-SHA256. The tag is part of the GCM
 * ciphertext, so a wrong password fails at the MAC during decryption and not a
 * single byte of plaintext is ever produced from it - which is what makes the
 * wrong-password test meaningful rather than a length check.
 *
 * The rounds count is written into the header so an archive made today still
 * opens after the parameter is raised.
 */
object ArchiveCrypto {
    /** "PTBKUP" followed by a format marker. */
    private val MAGIC = byteArrayOf(0x50, 0x54, 0x42, 0x4B, 0x55, 0x50, 0x01, 0x00)
    const val VERSION: Byte = 1
    const val DEFAULT_ROUNDS = 200_000
    private const val SALT_BYTES = 16
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128
    private const val KEY_BITS = 256

    class WrongPasswordException : Exception("archive could not be authenticated")
    class UnsupportedArchiveException(message: String) : Exception(message)

    fun encrypt(
        plaintext: InputStream,
        out: OutputStream,
        password: CharArray,
        rounds: Int = DEFAULT_ROUNDS,
    ) {
        val random = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
        val nonce = ByteArray(NONCE_BYTES).also { random.nextBytes(it) }
        val key = deriveKey(password, salt, rounds)

        val header = DataOutputStream(out)
        header.write(MAGIC)
        header.writeByte(VERSION.toInt())
        header.writeInt(rounds)
        header.write(salt)
        header.write(nonce)
        header.flush()

        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
        }
        CipherOutputStream(out, cipher).use { plaintext.copyTo(it, DEFAULT_BUFFER_SIZE) }
    }

    fun decrypt(archive: InputStream, out: OutputStream, password: CharArray) {
        val header = DataInputStream(archive)
        val magic = ByteArray(MAGIC.size)
        header.readFully(magic)
        if (!magic.contentEquals(MAGIC)) throw UnsupportedArchiveException("not a Tracker archive")

        val version = header.readByte()
        if (version != VERSION) throw UnsupportedArchiveException("archive version $version")

        val rounds = header.readInt()
        // A hostile header could ask for a billion rounds and hang the restore.
        if (rounds !in 10_000..2_000_000) throw UnsupportedArchiveException("implausible KDF rounds")

        val salt = ByteArray(SALT_BYTES).also { header.readFully(it) }
        val nonce = ByteArray(NONCE_BYTES).also { header.readFully(it) }
        val key = deriveKey(password, salt, rounds)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
        }
        try {
            CipherInputStream(archive, cipher).use { it.copyTo(out, DEFAULT_BUFFER_SIZE) }
        } catch (e: Exception) {
            // GCM surfaces a bad key as an integrity failure, which is the same
            // thing as a wrong password from the user's point of view.
            throw WrongPasswordException()
        }
    }

    private fun deriveKey(password: CharArray, salt: ByteArray, rounds: Int): SecretKeySpec {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(password, salt, rounds, KEY_BITS)
        return try {
            SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
        } finally {
            spec.clearPassword()
        }
    }
}
