package com.bhumiha22.ghostroom.data.crypto

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec

@Serializable
data class TurnConfig(
    val url: String = "",
    val username: String = "",
    val credential: String = ""
) {
    val isConfigured: Boolean
        get() = url.trim().let { it.startsWith("turn:") || it.startsWith("turns:") }
}

/**
 * Manages hardware-backed AndroidKeyStore keys (StrongBox HSM when available, TEE fallback,
 * `unlockedDeviceRequired = true`), the wrapped SQLCipher database passphrase, field-level
 * AES-256-GCM envelope keys, the sealed P-256 ECDH identity keypair, brute-force PIN lockout,
 * salted PBKDF2 PIN/decoy verification, and encrypted server/relay settings.
 */
object KeystoreManager {

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    internal const val MASTER_KEY_ALIAS = "ghostroom_master_aes_key"
    internal const val IDENTITY_KEY_ALIAS = "ghostroom_identity_ec_key"
    internal const val PREFS_NAME = "ghostroom_secure_vault"

    private const val KEY_DB_PASSPHRASE_CT = "db_passphrase_ct"
    private const val KEY_DB_PASSPHRASE_IV = "db_passphrase_iv"
    private const val KEY_LOCAL_FIELD_CT = "local_field_key_ct"
    private const val KEY_LOCAL_FIELD_IV = "local_field_key_iv"
    private const val KEY_ECDH_PRIV_CT = "ecdh_priv_ct"
    private const val KEY_ECDH_PRIV_IV = "ecdh_priv_iv"
    private const val KEY_ECDH_PUB_B64 = "ecdh_pub_b64"
    private const val KEY_MASTER_STRONGBOX = "master_is_strongbox"

    private const val KEY_LOCAL_PEER_ID = "local_peer_id"
    private const val KEY_DISPLAY_NAME = "local_display_name"
    private const val KEY_SIGNALING_URL = "signaling_url"
    private const val KEY_TURN_CONFIG_ENC = "turn_config_enc"
    private const val KEY_PRIMARY_PIN_HASH = "primary_pin_hash"
    private const val KEY_PRIMARY_PIN_SALT = "primary_pin_salt"
    private const val KEY_DECOY_PIN_HASH = "decoy_pin_hash"
    private const val KEY_DECOY_PIN_SALT = "decoy_pin_salt"
    private const val KEY_BIOMETRIC_ENABLED = "biometric_enabled"
    private const val KEY_FAILED_ATTEMPTS = "failed_pin_attempts"
    private const val KEY_LOCKOUT_UNTIL_MS = "lockout_until_ms"
    private const val KEY_AUTO_WIPE_ENABLED = "auto_wipe_on_brute_force"
    private const val KEY_AUTO_LOCK_SECONDS = "auto_lock_timeout_seconds"

    private const val LOCAL_ENC_PREFIX = "enc:v1:"
    private const val GCM_TAG_BITS = 128
    private const val PASSPHRASE_BYTES = 32
    private const val SALT_BYTES = 16
    private const val PBKDF2_ITERATIONS = 180_000
    private const val PBKDF2_KEY_BITS = 256
    const val MAX_FAILED_ATTEMPTS_AUTO_WIPE = 10
    const val DEFAULT_AUTO_LOCK_SECONDS = 30
    private const val DEFAULT_SIGNALING_URL = "wss://signal.ghostroom.local/ws"

    private val lock = Any()
    private val secureRandom = SecureRandom()
    private val localJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    enum class PinCheckResult {
        PRIMARY_UNLOCK,
        DECOY_WIPE,
        INVALID,
        LOCKED_OUT,
        AUTO_WIPE_TRIGGERED,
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

    fun isAutoWipeEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_WIPE_ENABLED, false)

    fun setAutoWipeEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_WIPE_ENABLED, enabled).commit()
    }

    fun getAutoLockTimeoutSeconds(context: Context): Int =
        prefs(context).getInt(KEY_AUTO_LOCK_SECONDS, DEFAULT_AUTO_LOCK_SECONDS)

    fun setAutoLockTimeoutSeconds(context: Context, seconds: Int) {
        prefs(context).edit().putInt(KEY_AUTO_LOCK_SECONDS, seconds.coerceAtLeast(0)).commit()
    }

    fun getFailedPinAttempts(context: Context): Int =
        prefs(context).getInt(KEY_FAILED_ATTEMPTS, 0)

    fun getLockoutRemainingSeconds(context: Context): Int {
        val until = prefs(context).getLong(KEY_LOCKOUT_UNTIL_MS, 0L)
        val remainingMs = until - System.currentTimeMillis()
        return if (remainingMs > 0L) ((remainingMs + 999L) / 1000L).toInt() else 0
    }

    fun clearFailedPinAttempts(context: Context) {
        prefs(context).edit()
            .putInt(KEY_FAILED_ATTEMPTS, 0)
            .putLong(KEY_LOCKOUT_UNTIL_MS, 0L)
            .commit()
    }

    fun getSecurityHardwareLabel(context: Context): String {
        getOrCreateMasterKey(context)
        val isStrongBox = prefs(context).getBoolean(KEY_MASTER_STRONGBOX, false)
        return if (isStrongBox) {
            "StrongBox HSM (AES-256-GCM)"
        } else {
            "TEE Hardware Keystore (AES-256-GCM)"
        }
    }

    /**
     * Configures the primary unlock PIN, optional real-wipe Decoy PIN, biometric preference,
     * and optional brute-force auto-wipe threshold (10 consecutive wrong attempts).
     */
    fun configurePins(
        context: Context,
        primaryPin: String,
        decoyPin: String?,
        biometricEnabled: Boolean = true
    ) {
        configurePins(
            context = context,
            primaryPin = primaryPin,
            decoyPin = decoyPin,
            biometricEnabled = biometricEnabled,
            autoWipeOnBruteForce = false
        )
    }

    fun configurePins(
        context: Context,
        primaryPin: String,
        decoyPin: String?,
        biometricEnabled: Boolean,
        autoWipeOnBruteForce: Boolean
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
            .putBoolean(KEY_AUTO_WIPE_ENABLED, autoWipeOnBruteForce)
            .putInt(KEY_FAILED_ATTEMPTS, 0)
            .putLong(KEY_LOCKOUT_UNTIL_MS, 0L)

        if (!decoyPin.isNullOrEmpty()) {
            val decoySalt = randomBytes(SALT_BYTES)
            val decoyHash = pbkdf2(decoyPin, decoySalt)
            editor.putString(KEY_DECOY_PIN_HASH, encodeB64(decoyHash))
                .putString(KEY_DECOY_PIN_SALT, encodeB64(decoySalt))
        } else {
            editor.remove(KEY_DECOY_PIN_HASH).remove(KEY_DECOY_PIN_SALT)
        }
        editor.commit()
        GhostCipher.zeroize(primaryHash, primarySalt)
    }

    /**
     * Checks an entered PIN against decoy PIN (priority) and primary PIN using constant-time
     * comparison with exponential backoff lockout and optional auto-wipe after 10 failures.
     */
    fun verifyPin(context: Context, pin: String): PinCheckResult {
        val p = prefs(context)
        if (!isVaultConfigured(context)) return PinCheckResult.NOT_CONFIGURED

        if (getLockoutRemainingSeconds(context) > 0) {
            return PinCheckResult.LOCKED_OUT
        }

        val decoyHashB64 = p.getString(KEY_DECOY_PIN_HASH, null)
        val decoySaltB64 = p.getString(KEY_DECOY_PIN_SALT, null)
        if (!decoyHashB64.isNullOrEmpty() && !decoySaltB64.isNullOrEmpty()) {
            val expectedDecoy = decodeB64(decoyHashB64)
            val actualDecoy = pbkdf2(pin, decodeB64(decoySaltB64))
            val decoyMatch = MessageDigest.isEqual(expectedDecoy, actualDecoy)
            GhostCipher.zeroize(actualDecoy, expectedDecoy)
            if (decoyMatch) return PinCheckResult.DECOY_WIPE
        }

        val primaryHashB64 = p.getString(KEY_PRIMARY_PIN_HASH, null) ?: return PinCheckResult.INVALID
        val primarySaltB64 = p.getString(KEY_PRIMARY_PIN_SALT, null) ?: return PinCheckResult.INVALID
        val expectedPrimary = decodeB64(primaryHashB64)
        val actualPrimary = pbkdf2(pin, decodeB64(primarySaltB64))
        val primaryMatch = MessageDigest.isEqual(expectedPrimary, actualPrimary)
        GhostCipher.zeroize(actualPrimary, expectedPrimary)

        if (primaryMatch) {
            clearFailedPinAttempts(context)
            return PinCheckResult.PRIMARY_UNLOCK
        }

        val failures = p.getInt(KEY_FAILED_ATTEMPTS, 0) + 1
        val lockoutMs = when {
            failures >= 9 -> 120_000L
            failures >= 7 -> 30_000L
            failures >= 5 -> 5_000L
            else -> 0L
        }
        p.edit()
            .putInt(KEY_FAILED_ATTEMPTS, failures)
            .putLong(KEY_LOCKOUT_UNTIL_MS, if (lockoutMs > 0L) System.currentTimeMillis() + lockoutMs else 0L)
            .commit()

        if (isAutoWipeEnabled(context) && failures >= MAX_FAILED_ATTEMPTS_AUTO_WIPE) {
            return PinCheckResult.AUTO_WIPE_TRIGGERED
        }
        return PinCheckResult.INVALID
    }

    /**
     * Returns the decrypted 32-byte SQLCipher passphrase, sealed at rest inside
     * StrongBox/TEE-backed AndroidKeyStore AES-256-GCM.
     */
    fun getOrCreateDatabasePassphrase(context: Context): ByteArray = synchronized(lock) {
        unsealOrCreateSecret(context, KEY_DB_PASSPHRASE_CT, KEY_DB_PASSPHRASE_IV, PASSPHRASE_BYTES)
    }

    /**
     * Encrypts a string column value with a dedicated 256-bit AES-256-GCM key before inserting
     * into SQLCipher (double-layer envelope encryption at rest).
     */
    fun encryptLocalString(context: Context, plaintext: String, aad: String): String {
        val key = getOrCreateLocalFieldKey(context)
        return try {
            val env = GhostCipher.encryptAesGcm(
                key = key,
                plaintext = plaintext.toByteArray(Charsets.UTF_8),
                aad = aad.toByteArray(Charsets.UTF_8)
            )
            LOCAL_ENC_PREFIX + localJson.encodeToString(EncryptedEnvelope.serializer(), env)
        } finally {
            GhostCipher.zeroize(key)
        }
    }

    /**
     * Decrypts a double-encrypted column value, gracefully returning legacy plaintext rows from v1.0.0.
     */
    fun decryptLocalString(context: Context, stored: String, aad: String): String {
        if (!stored.startsWith(LOCAL_ENC_PREFIX)) return stored
        val key = getOrCreateLocalFieldKey(context)
        return try {
            val env = localJson.decodeFromString(
                EncryptedEnvelope.serializer(),
                stored.removePrefix(LOCAL_ENC_PREFIX)
            )
            String(
                GhostCipher.decryptAesGcm(key, env, aad.toByteArray(Charsets.UTF_8)),
                Charsets.UTF_8
            )
        } catch (_: Exception) {
            "[Encrypted message unavailable — key changed or tampered]"
        } finally {
            GhostCipher.zeroize(key)
        }
    }

    /**
     * Returns the local P-256 ECDH X.509 public key bytes (sealing the private key under the
     * hardware master key so ECDH works identically on Android 10–17).
     */
    fun getOrCreateIdentityPublicKey(context: Context): ByteArray = synchronized(lock) {
        val p = prefs(context)
        val existingPub = p.getString(KEY_ECDH_PUB_B64, null)
        val existingPriv = p.getString(KEY_ECDH_PRIV_CT, null)
        if (!existingPub.isNullOrEmpty() && !existingPriv.isNullOrEmpty()) {
            return decodeB64(existingPub)
        }
        val keyPair = GhostCipher.generateEcKeyPair()
        val privBytes = keyPair.private.encoded
        val pubBytes = keyPair.public.encoded
        sealSecret(context, KEY_ECDH_PRIV_CT, KEY_ECDH_PRIV_IV, privBytes)
        GhostCipher.zeroize(privBytes)
        p.edit().putString(KEY_ECDH_PUB_B64, encodeB64(pubBytes)).commit()
        ensureHardwareSigningKeyPresent(context)
        pubBytes
    }

    /**
     * Unseals the local P-256 ECDH private key briefly in memory for key agreement.
     */
    fun getOrCreateIdentityPrivateKey(context: Context): PrivateKey = synchronized(lock) {
        getOrCreateIdentityPublicKey(context)
        val privBytes = unsealSecret(context, KEY_ECDH_PRIV_CT, KEY_ECDH_PRIV_IV)
            ?: error("Identity private key unavailable.")
        try {
            GhostCipher.decodeEcPrivateKey(privBytes)
        } finally {
            GhostCipher.zeroize(privBytes)
        }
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
            ?.takeIf { it.startsWith("wss://") }
            ?: DEFAULT_SIGNALING_URL

    /**
     * Persists the signaling server URL; strictly rejects unencrypted `ws://` / `http://` schemes.
     */
    fun setSignalingUrl(context: Context, url: String) {
        val cleaned = url.trim()
        require(cleaned.startsWith("wss://")) {
            "Signaling URL must use encrypted TLS (wss://)."
        }
        prefs(context).edit().putString(KEY_SIGNALING_URL, cleaned).commit()
    }

    fun getTurnConfig(context: Context): TurnConfig {
        val stored = prefs(context).getString(KEY_TURN_CONFIG_ENC, null) ?: return TurnConfig()
        return runCatching {
            val raw = decryptLocalString(context, stored, "turn_config")
            localJson.decodeFromString(TurnConfig.serializer(), raw)
        }.getOrDefault(TurnConfig())
    }

    fun setTurnConfig(context: Context, config: TurnConfig) {
        val trimmedUrl = config.url.trim()
        if (trimmedUrl.isNotEmpty()) {
            require(trimmedUrl.startsWith("turn:") || trimmedUrl.startsWith("turns:")) {
                "TURN URL must start with turn: or turns:."
            }
        }
        val clean = config.copy(
            url = trimmedUrl,
            username = config.username.trim(),
            credential = config.credential
        )
        val encoded = localJson.encodeToString(TurnConfig.serializer(), clean)
        val encrypted = encryptLocalString(context, encoded, "turn_config")
        prefs(context).edit().putString(KEY_TURN_CONFIG_ENC, encrypted).commit()
    }

    private fun getOrCreateLocalFieldKey(context: Context): ByteArray = synchronized(lock) {
        unsealOrCreateSecret(context, KEY_LOCAL_FIELD_CT, KEY_LOCAL_FIELD_IV, GhostCipher.AES_KEY_BYTES)
    }

    private fun unsealOrCreateSecret(
        context: Context,
        ctKey: String,
        ivKey: String,
        sizeBytes: Int
    ): ByteArray {
        val existing = unsealSecret(context, ctKey, ivKey)
        if (existing != null) return existing
        val generated = randomBytes(sizeBytes)
        sealSecret(context, ctKey, ivKey, generated)
        return generated
    }

    private fun sealSecret(context: Context, ctKey: String, ivKey: String, secret: ByteArray) {
        val masterKey = getOrCreateMasterKey(context)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, masterKey)
        val ciphertext = cipher.doFinal(secret)
        val iv = cipher.iv
        prefs(context).edit()
            .putString(ctKey, encodeB64(ciphertext))
            .putString(ivKey, encodeB64(iv))
            .commit()
    }

    private fun unsealSecret(context: Context, ctKey: String, ivKey: String): ByteArray? {
        val p = prefs(context)
        val ctB64 = p.getString(ctKey, null)
        val ivB64 = p.getString(ivKey, null)
        if (ctB64.isNullOrEmpty() || ivB64.isNullOrEmpty()) return null
        val masterKey = getOrCreateMasterKey(context)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                masterKey,
                GCMParameterSpec(GCM_TAG_BITS, decodeB64(ivB64))
            )
            cipher.doFinal(decodeB64(ctB64))
        } catch (_: Exception) {
            null
        }
    }

    private fun getOrCreateMasterKey(context: Context): SecretKey {
        val ks = keyStore()
        val existing = ks.getEntry(MASTER_KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val hasStrongBox = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)

        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE
        )

        if (hasStrongBox) {
            try {
                keyGenerator.init(buildMasterKeySpec(useStrongBox = true))
                val key = keyGenerator.generateKey()
                prefs(context).edit().putBoolean(KEY_MASTER_STRONGBOX, true).commit()
                return key
            } catch (_: StrongBoxUnavailableException) {
                // Fall through cleanly to TEE-backed AndroidKeyStore.
            } catch (_: Exception) {
                // Some OEMs throw ProviderException when StrongBox is busy or degraded.
            }
        }

        keyGenerator.init(buildMasterKeySpec(useStrongBox = false))
        prefs(context).edit().putBoolean(KEY_MASTER_STRONGBOX, false).commit()
        return keyGenerator.generateKey()
    }

    private fun buildMasterKeySpec(useStrongBox: Boolean): KeyGenParameterSpec {
        val builder = KeyGenParameterSpec.Builder(
            MASTER_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .setUnlockedDeviceRequired(true)
        if (useStrongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            builder.setIsStrongBoxBacked(true)
        }
        return builder.build()
    }

    private fun ensureHardwareSigningKeyPresent(context: Context) {
        val ks = keyStore()
        if (ks.containsAlias(IDENTITY_KEY_ALIAS)) return
        val hasStrongBox = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
        val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
        if (hasStrongBox) {
            try {
                kpg.initialize(buildSigningKeySpec(useStrongBox = true))
                kpg.generateKeyPair()
                return
            } catch (_: Exception) {
                // Fallback to TEE below.
            }
        }
        runCatching {
            kpg.initialize(buildSigningKeySpec(useStrongBox = false))
            kpg.generateKeyPair()
        }
    }

    private fun buildSigningKeySpec(useStrongBox: Boolean): KeyGenParameterSpec {
        val builder = KeyGenParameterSpec.Builder(
            IDENTITY_KEY_ALIAS,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
        )
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setUnlockedDeviceRequired(true)
        if (useStrongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            builder.setIsStrongBoxBacked(true)
        }
        return builder.build()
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
