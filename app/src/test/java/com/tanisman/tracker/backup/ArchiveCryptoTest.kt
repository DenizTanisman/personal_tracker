package com.tanisman.tracker.backup

import com.google.common.truth.Truth.assertThat
import com.tanisman.tracker.data.backup.ArchiveCrypto
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Test

/**
 * M2.2 and M2.4 - the archive format, and the wrong-password path that has to
 * fail at the MAC rather than produce plausible rubbish.
 */
class ArchiveCryptoTest {

    private val payload = "olay gunlugu icerigi, birkac kilobayt".repeat(200).toByteArray()

    /** Kept low here only so the suite is not dominated by key derivation. */
    private val rounds = 12_000

    private fun encrypt(password: String): ByteArray {
        val out = ByteArrayOutputStream()
        ArchiveCrypto.encrypt(ByteArrayInputStream(payload), out, password.toCharArray(), rounds)
        return out.toByteArray()
    }

    @Test
    fun `an archive round trips`() {
        val archive = encrypt("dogru-parola")
        val restored = ByteArrayOutputStream()
        ArchiveCrypto.decrypt(ByteArrayInputStream(archive), restored, "dogru-parola".toCharArray())
        assertThat(restored.toByteArray()).isEqualTo(payload)
    }

    @Test
    fun `the wrong password fails at the MAC and yields nothing`() {
        val archive = encrypt("dogru-parola")
        val restored = ByteArrayOutputStream()
        try {
            ArchiveCrypto.decrypt(ByteArrayInputStream(archive), restored, "yanlis".toCharArray())
            throw AssertionError("a wrong password must not decrypt")
        } catch (e: ArchiveCrypto.WrongPasswordException) {
            // GCM authenticates before it releases plaintext, so nothing usable
            // reaches the caller.
            assertThat(restored.size()).isEqualTo(0)
        }
    }

    @Test
    fun `a tampered ciphertext is rejected`() {
        val archive = encrypt("dogru-parola")
        // Flip a byte well inside the ciphertext.
        archive[archive.size / 2] = (archive[archive.size / 2] + 1).toByte()
        try {
            ArchiveCrypto.decrypt(
                ByteArrayInputStream(archive),
                ByteArrayOutputStream(),
                "dogru-parola".toCharArray(),
            )
            throw AssertionError("a tampered archive must not decrypt")
        } catch (e: ArchiveCrypto.WrongPasswordException) {
            // Expected: integrity failure and wrong key are indistinguishable,
            // which is the correct behaviour.
        }
    }

    @Test
    fun `a foreign file is refused before any key derivation`() {
        val notAnArchive = ByteArray(64) { it.toByte() }
        try {
            ArchiveCrypto.decrypt(
                ByteArrayInputStream(notAnArchive),
                ByteArrayOutputStream(),
                "x".toCharArray(),
            )
            throw AssertionError("expected the magic check to fail")
        } catch (e: ArchiveCrypto.UnsupportedArchiveException) {
            assertThat(e.message).contains("not a Tracker archive")
        }
    }

    @Test
    fun `an implausible rounds header is refused rather than obeyed`() {
        // A hostile header asking for a billion rounds would hang the restore.
        val archive = encrypt("dogru-parola").copyOf()
        // rounds sits at offset 9, big-endian, right after MAGIC and version.
        archive[9] = 0x7F
        archive[10] = 0x00
        archive[11] = 0x00
        archive[12] = 0x00
        try {
            ArchiveCrypto.decrypt(
                ByteArrayInputStream(archive),
                ByteArrayOutputStream(),
                "dogru-parola".toCharArray(),
            )
            throw AssertionError("expected the rounds guard to fire")
        } catch (e: ArchiveCrypto.UnsupportedArchiveException) {
            assertThat(e.message).contains("KDF rounds")
        }
    }

    @Test
    fun `two archives of the same content differ`() {
        // A fresh salt and nonce each time, so identical backups are not
        // identifiable as identical from the outside.
        assertThat(encrypt("p")).isNotEqualTo(encrypt("p"))
    }

    @Test
    fun `the default rounds count meets the plan minimum`() {
        assertThat(ArchiveCrypto.DEFAULT_ROUNDS).isAtLeast(150_000)
    }
}
