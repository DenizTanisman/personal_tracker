package com.tanisman.tracker.data.db

import android.content.Context
import android.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Holds the SQLCipher passphrase.
 *
 * The key is 32 random bytes generated once on first launch and kept in
 * `EncryptedSharedPreferences`, whose own master key lives in the Android
 * Keystore and never leaves it. The passphrase itself is therefore only ever in
 * memory while the database is being opened.
 *
 * There is deliberately no fallback. If the Keystore is unavailable the app
 * fails to start; it does not open a plaintext database, because a user who
 * cannot tell the difference would keep using it.
 */
@Singleton
class DatabaseKeyStore @Inject constructor(
    private val context: Context,
) {
    /** Thrown when encrypted storage cannot be established. Never caught to fall back. */
    class UnavailableException(message: String, cause: Throwable?) : IllegalStateException(message, cause)

    private val prefs by lazy {
        try {
            val masterKey = MasterKey.Builder(context, MASTER_KEY_ALIAS)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context,
                PREFS_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        } catch (t: Throwable) {
            // Message names the failure without echoing any key material or a
            // stack trace (0.4 GÜVENLİK PROTOKOLÜ).
            throw UnavailableException("encrypted preferences unavailable", t)
        }
    }

    /**
     * The passphrase, generated on first call.
     *
     * Returns a fresh copy each time so the caller can zero it after the
     * database is open without invalidating the stored value.
     */
    fun passphrase(): ByteArray = keyFor(KEY_DB_PASSPHRASE)

    /**
     * A 32-byte key of its own, generated on first call and kept beside the
     * database passphrase.
     *
     * One key per purpose rather than one key for everything: the assistant
     * index and the raw source cache can be thrown away and rebuilt, and the
     * day either of them is dropped its key goes with it without touching the
     * ledger's.
     */
    fun keyFor(name: String): ByteArray {
        val existing = prefs.getString(name, null)
        if (existing != null) {
            val decoded = Base64.decode(existing, Base64.NO_WRAP)
            if (decoded.size == KEY_BYTES) return decoded
            // A stored key of the wrong length means corruption, not a key.
            // Replacing it would silently orphan the database, so it is refused.
            throw UnavailableException("stored key has an unexpected length", null)
        }
        val fresh = ByteArray(KEY_BYTES).also { SecureRandom().nextBytes(it) }
        val stored = prefs.edit()
            .putString(name, Base64.encodeToString(fresh, Base64.NO_WRAP))
            .commit()
        if (!stored) throw UnavailableException("key could not be persisted", null)
        return fresh
    }

    /** True once a key exists — used by the restore path to detect a fresh install. */
    fun hasKey(): Boolean = prefs.contains(KEY_DB_PASSPHRASE)

    companion object {
        private const val MASTER_KEY_ALIAS = "tracker_master_key"
        private const val PREFS_NAME = "tracker_secure_prefs"
        private const val KEY_DB_PASSPHRASE = "db_passphrase"
        private const val KEY_BYTES = 32

        /** The assistant index — a cache of other apps' data (ÜR-03). */
        const val ASSISTANT_DB = "assistant_db_passphrase"

        /** The raw source files the index is rebuilt from. */
        const val RAW_STORE = "raw_store_key"
    }
}
