package com.ipcamera.security

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Stores only a salted PBKDF2 hash of the password (never the plaintext), inside
 * EncryptedSharedPreferences whose key lives in the Android Keystore.
 */
class CredentialStore(context: Context) {

    private val prefs: SharedPreferences = EncryptedSharedPreferences.create(
        context,
        "secure_prefs",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    // Cache of recently verified Authorization headers (hashed) so streaming clients
    // don't pay the PBKDF2 cost on every request. Cleared whenever credentials change.
    private val verified = java.util.concurrent.ConcurrentHashMap<String, Long>()

    val username: String get() = USERNAME

    fun hasCredentials(): Boolean = prefs.contains(KEY_HASH)

    /** Generates a new random password, stores its hash, and returns the plaintext ONCE. */
    fun resetPassword(): String {
        val password = randomPassword()
        val salt = ByteArray(16).also { rng.nextBytes(it) }
        prefs.edit()
            .putString(KEY_SALT, b64(salt))
            .putString(KEY_HASH, b64(pbkdf2(password.toCharArray(), salt)))
            .apply()
        verified.clear()
        return password
    }

    fun verify(user: String, password: String, authHeaderForCache: String): Boolean {
        val now = System.currentTimeMillis()
        val cacheKey = sha256Hex(authHeaderForCache)
        verified[cacheKey]?.let { if (it > now) return true else verified.remove(cacheKey) }

        val salt = prefs.getString(KEY_SALT, null)?.let(::unb64) ?: return false
        val expected = prefs.getString(KEY_HASH, null)?.let(::unb64) ?: return false
        val actual = pbkdf2(password.toCharArray(), salt)
        // Always evaluate both comparisons so timing doesn't reveal which part was wrong.
        val userOk = MessageDigest.isEqual(user.toByteArray(), USERNAME.toByteArray())
        val passOk = MessageDigest.isEqual(actual, expected)
        val ok = userOk && passOk
        if (ok) verified[cacheKey] = now + CACHE_TTL_MS
        return ok
    }

    /** Random per-install password used to protect the TLS PKCS12 keystore file. */
    fun keystorePassword(): CharArray {
        prefs.getString(KEY_KS_PASS, null)?.let { return it.toCharArray() }
        val p = b64(ByteArray(32).also { rng.nextBytes(it) })
        prefs.edit().putString(KEY_KS_PASS, p).apply()
        return p.toCharArray()
    }

    fun getString(key: String, default: String? = null): String? = prefs.getString(key, default)
    fun putString(key: String, value: String) = prefs.edit().putString(key, value).apply()
    fun getBoolean(key: String, default: Boolean) = prefs.getBoolean(key, default)
    fun putBoolean(key: String, value: Boolean) = prefs.edit().putBoolean(key, value).apply()

    private fun pbkdf2(password: CharArray, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(password, salt, ITERATIONS, 256)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun randomPassword(): String {
        // 24 chars from a 56-symbol alphabet (no look-alikes) ≈ 139 bits of entropy.
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789"
        return buildString { repeat(24) { append(alphabet[rng.nextInt(alphabet.length)]) } }
    }

    private fun sha256Hex(s: String) =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun unb64(s: String) = Base64.decode(s, Base64.NO_WRAP)

    companion object {
        const val USERNAME = "camera"
        private const val KEY_SALT = "pw_salt"
        private const val KEY_HASH = "pw_hash"
        private const val KEY_KS_PASS = "ks_pass"
        private const val ITERATIONS = 150_000
        private const val CACHE_TTL_MS = 5 * 60 * 1000L
        private val rng = SecureRandom()
    }
}
