package com.bhumiha22.ghostroom.data.crypto

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec

/**
 * Manages hardware-backed AndroidKeyStore keys, the wrapped SQLCipher database passphrase,
 * the local EC P-256 identity keypair, and salted PBKDF2 digests for primary & decoy PINs.
 */
object KeystoreManager {

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    internal const val MASTER_KEY_ALIAS = "ghostroom_master_aes_key"
    internal const val IDENTITY_KEY_ALIAS = "ghostroom_identity_ec_key"
    internal const val PREFS_NAME = "ghostroom_secure_vault"

    private const val KEY_DB_PASSPHRASE_CT = "db_passphrase_ct"
    private const val KEY_DB_PASSPHRASE_IV = "db_passphrase_iv"
    private const val KEY_LOCAL_PEER_ID = "local_peer_id"
    private const val KEY_DISPLAY_NAME = "local_display_name"
    private const val KEY_SIGNALING_URL = "signaling_url"
    private const val KEY_PRIMARY_PIN_HASH = "primary_pin_hash"
    private const val KEY_PRIMARY_PIN_SALT = "primary_pin_salt"
    private const val KEY_DECOY_PIN_HASH = "decoy_pin_hash"
    private const val KEY_DECOY_PIN_SALT = "decoy_pin_salt"
    private const val KEY_BIOMETRIC_ENABLED = "biometric_enabled"
    private const val KEY_IDENTITY_PUB_FALLBACK = "identity_pub_fallback"

    private const val GCM_TAG_BITS = 128
    private const val PASSPHRASE_BYTES = 32
    private const val SALT_BYTES = 16
    private const val PBKDF2_ITERATIONS = 120_000
    private const val PBKDF2_KEY_BITS = 256
    private const val DEFAULT_SIGNALING_URL = "wss://signal.ghostroom.local/ws"

    private val lock = Any()
    private val secureRandom = SecureRandom()

    enum class PinCheckResult {
        PRIMARY_UNLOCK,
        DECOY_WIPE,
        INVALID,
        NOT_CONFIGURED
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun keyStore(): KeyStore =
        KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    fun isVaultConfigured(context: Context): Boolean {
        val p = prefs(context)
        return p.contains(KEY_PRIMARY_PIN_HASH) && p.contains(KEY_PRIMARY_PIN_SALT)
    }

    fun hasDecoyPinConfigured(context: Context): Boolean {
        val p = prefs(context)
        return p.contains(KEY_DECOY_PIN_HASH) && p.contains(KEY_DECOY_PIN_SALT)
    }

    fun isBiometricEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_BIOMETRIC_ENABLED, true)

    fun setBiometricEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_BIOMETRIC_ENABLED, enabled).commit()
    }

    /**
     * Configures the primary unlock PIN and optional real-wipe Decoy PIN.
     * Both must be at least 4 digits and must not match.
     */
    fun configurePins(
        context: Context,
        primaryPin: String,
        decoyPin: String?,
        biometricEnabled: Boolean = true
    ) {
        require(primaryPin.length >= 4) { "Primary PIN must be at least 4 digits." }
        if (!decoyPin.isNullOrEmpty()) {
            require(decoyPin.length >= 4) { "Decoy PIN must be at least 4 digits." }
            require(decoyPin != primaryPin) { "Decoy PIN must differ from primary PIN." }
        }
        val primarySalt = randomBytes(SALT_BYTES)
        val primaryHash = pbkdf2(primaryPin, primarySalt)
        val editor = prefs(context).edit()
            .putString(KEY_PRIMARY_PIN_HASH, encodeB64(primaryHash))
            .putString(KEY_PRIMARY_PIN_SALT, encodeB64(primarySalt))
            .putBoolean(KEY_BIOMETRIC_ENABLED, biometricEnabled)

        if (!decoyPin.isNullOrEmpty()) {
            val decoySalt = randomBytes(SALT_BYTES)
            val decoyHash = pbkdf2(decoyPin, decoySalt)
            editor.putString(KEY_DECOY_PIN_HASH, encodeB64(decoyHash))
                .putString(KEY_DECOY_PIN_SALT, encodeB64(decoySalt))
        } else {
            editor.remove(KEY_DECOY_PIN_HASH).remove(KEY_DECOY_PIN_SALT)
        }
        editor.commit()
    }

    /**
     * Checks an entered PIN against both the decoy PIN (checked first if present) and primary PIN
     * using constant-time byte comparisons.
     */
    fun verifyPin(context: Context, pin: String): PinCheckResult {
        val p = prefs(context)
        if (!isVaultConfigured(context)) return PinCheckResult.NOT_CONFIGURED

        val decoyHashB64 = p.getString(KEY_DECOY_PIN_HASH, null)
        val decoySaltB64 = p.getString(KEY_DECOY_PIN_SALT, null)
        if (!decoyHashB64.isNullOrEmpty() && !decoySaltB64.isNullOrEmpty()) {
            val expectedDecoy = decodeB64(decoyHashB64)
            val actualDecoy = pbkdf2(pin, decodeB64(decoySaltB64))
            val decoyMatch = MessageDigest.isEqual(expectedDecoy, actualDecoy)
            actualDecoy.fill(0)
            if (decoyMatch) return PinCheckResult.DECOY_WIPE
        }

        val primaryHashB64 = p.getString(KEY_PRIMARY_PIN_HASH, null) ?: return PinCheckResult.INVALID
        val primarySaltB64 = p.getString(KEY_PRIMARY_PIN_SALT, null) ?: return PinCheckResult.INVALID
        val expectedPrimary = decodeB64(primaryHashB64)
        val actualPrimary = pbkdf2(pin, decodeB64(primarySaltB64))
        val primaryMatch = MessageDigest.isEqual(expectedPrimary, actualPrimary)
        actualPrimary.fill(0)

        return if (primaryMatch) PinCheckResult.PRIMARY_UNLOCK else PinCheckResult.INVALID
    }

    /**
     * Returns the decrypted 32-byte SQLCipher passphrase, creating and sealing a new random one
     * under the AndroidKeyStore AES-GCM master key on first access.
     * Caller should zero the returned array after passing it to SQLCipher when possible.
     */
    fun getOrCreateDatabasePassphrase(context: Context): ByteArray = synchronized(lock) {
        val p = prefs(context)
        val ctB64 = p.getString(KEY_DB_PASSPHRASE_CT, null)
        val ivB64 = p.getString(KEY_DB_PASSPHRASE_IV, null)
        val masterKey = getOrCreateMasterKey()

        if (!ctB64.isNullOrEmpty() && !ivB64.isNullOrEmpty()) {
            return try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(
                    Cipher.DECRYPT_MODE,
                    masterKey,
                    GCMParameterSpec(GCM_TAG_BITS, decodeB64(ivB64))
                )
                cipher.doFinal(decodeB64(ctB64))
            } catch (_: Exception) {
                createAndSealPassphrase(p, masterKey)
            }
        }
        createAndSealPassphrase(p, masterKey)
    }

    /**
     * Returns the local EC P-256 X.509 encoded public key bytes, generating the keypair inside
     * AndroidKeyStore if not present.
     */
    fun getOrCreateIdentityPublicKey(context: Context): ByteArray = synchronized(lock) {
        val ks = keyStore()
        if (!ks.containsAlias(IDENTITY_KEY_ALIAS)) {
            generateIdentityKeyPair()
        }
        val cert = ks.getCertificate(IDENTITY_KEY_ALIAS)
        if (cert != null) {
            return cert.publicKey.encoded
        }
        val p = prefs(context)
        val existing = p.getString(KEY_IDENTITY_PUB_FALLBACK, null)
        if (!existing.isNullOrEmpty()) {
            return decodeB64(existing)
        }
        val generated = randomBytes(32)
        p.edit().putString(KEY_IDENTITY_PUB_FALLBACK, encodeB64(generated)).commit()
        generated
    }

    fun getOrCreateIdentityPublicKeyBase64(context: Context): String =
        encodeB64(getOrCreateIdentityPublicKey(context))

    fun getOrCreateLocalPeerId(context: Context): String = synchronized(lock) {
        val p = prefs(context)
        val existing = p.getString(KEY_LOCAL_PEER_ID, null)
        if (!existing.isNullOrBlank()) return existing
        val pub = getOrCreateIdentityPublicKey(context)
        val digest = MessageDigest.getInstance("SHA-256").digest(pub)
        val peerId = "gr-" + digest.take(6).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        p.edit().putString(KEY_LOCAL_PEER_ID, peerId).commit()
        peerId
    }

    fun getLocalDisplayName(context: Context): String =
        prefs(context).getString(KEY_DISPLAY_NAME, null)
            ?.takeIf { it.isNotBlank() }
            ?: "Ghost-${getOrCreateLocalPeerId(context).takeLast(4).uppercase()}"

    fun setLocalDisplayName(context: Context, name: String) {
        prefs(context).edit().putString(KEY_DISPLAY_NAME, name.trim().take(32)).commit()
    }

    fun getSignalingUrl(context: Context): String =
        prefs(context).getString(KEY_SIGNALING_URL, DEFAULT_SIGNALING_URL)
            ?.takeIf { it.isNotBlank() }
            ?: DEFAULT_SIGNALING_URL

    fun setSignalingUrl(context: Context, url: String) {
        prefs(context).edit().putString(KEY_SIGNALING_URL, url.trim()).commit()
    }

    private fun createAndSealPassphrase(
        prefs: SharedPreferences,
        masterKey: SecretKey
    ): ByteArray {
        val passphrase = randomBytes(PASSPHRASE_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, masterKey)
        val ciphertext = cipher.doFinal(passphrase)
        val iv = cipher.iv
        prefs.edit()
            .putString(KEY_DB_PASSPHRASE_CT, encodeB64(ciphertext))
            .putString(KEY_DB_PASSPHRASE_IV, encodeB64(iv))
            .commit()
        return passphrase
    }

    private fun getOrCreateMasterKey(): SecretKey {
        val ks = keyStore()
        val existing = ks.getEntry(MASTER_KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE
        )
        val spec = KeyGenParameterSpec.Builder(
            MASTER_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private fun generateIdentityKeyPair() {
        val kpg = KeyPairGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_EC,
            ANDROID_KEYSTORE
        )
        val spec = KeyGenParameterSpec.Builder(
            IDENTITY_KEY_ALIAS,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
        )
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .build()
        kpg.initialize(spec)
        kpg.generateKeyPair()
    }

    private fun pbkdf2(pin: String, salt: ByteArray): ByteArray {
        val chars = pin.toCharArray()
        return try {
            val spec = PBEKeySpec(chars, salt, PBKDF2_ITERATIONS, PBKDF2_KEY_BITS)
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec)
                .encoded
        } finally {
            chars.fill('\u0000')
        }
    }

    private fun randomBytes(size: Int): ByteArray = ByteArray(size).also { secureRandom.nextBytes(it) }

    private fun encodeB64(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun decodeB64(value: String): ByteArray =
        Base64.decode(value, Base64.NO_WRAP)
}
