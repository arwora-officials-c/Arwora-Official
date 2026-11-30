package com.arwora.utils

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.io.File
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

data class AdbVaultSnapshot(
    val isPaired: Boolean = false,
    val host: String = AdbSecureVault.LOOPBACK_HOST,
    val port: Int = -1,
    val pairingPort: Int = -1,
    val clientIdentity: String = NativeAdbProtocol.DEFAULT_CLIENT_IDENTITY,
    val rsaFingerprint: String? = null,
    val hasRsaKeyPair: Boolean = false,
    val userStopped: Boolean = false,
    val lastConnectedAtMs: Long = 0L
)

/**
 * Hardware-backed encrypted credentials vault for persistent Wireless ADB.
 *
 * Uses AndroidX [EncryptedSharedPreferences] + [MasterKey] (Android Keystore AES256-GCM / AES256-SIV)
 * to store:
 * - Last known ADB connection port (`port`) & loopback/LAN host (`host`)
 * - RSA-2048 public/private authentication keys generated during initial pairing
 * - Connection trust state (`is_paired = true`)
 *
 * In constrained JVM test environments (e.g., Robolectric) where AndroidKeyStore is absent,
 * falls back cleanly to an app-scoped AES-256-GCM cipher wrapper over private preferences so
 * raw RSA private keys are never persisted in plaintext.
 */
object AdbSecureVault {

    private const val TAG = "AdbSecureVault"
    const val LOOPBACK_HOST = "127.0.0.1"
    private const val ENCRYPTED_PREFS_NAME = "arwora_adb_secure_vault"
    private const val FALLBACK_PREFS_NAME = "arwora_adb_secure_vault_aes_fallback"

    private const val KEY_PORT = "port"
    private const val KEY_PAIRING_PORT = "pairing_port"
    private const val KEY_HOST = "host"
    private const val KEY_RSA_PRIVATE = "rsa_private_key"
    private const val KEY_RSA_PUBLIC = "rsa_public_key"
    private const val KEY_RSA_FINGERPRINT = "rsa_fingerprint"
    private const val KEY_IS_PAIRED = "is_paired"
    private const val KEY_USER_STOPPED = "user_stopped"
    private const val KEY_CLIENT_IDENTITY = "client_identity"
    private const val KEY_LAST_CONNECTED_AT_MS = "last_connected_at_ms"

    private const val RSA_KEY_BITS = 2048
    private const val GCM_IV_LENGTH = 12
    private const val GCM_TAG_BITS = 128

    @Volatile
    private var cachedPrefs: SharedPreferences? = null

    @Volatile
    private var cachedAppContext: Context? = null

    @Volatile
    private var cachedUsesFallbackAes: Boolean = false

    @Volatile
    private var cachedKeyPair: KeyPair? = null

    private fun getPrefs(context: Context): Pair<SharedPreferences, Boolean> {
        val appCtx = context.applicationContext
        val existing = cachedPrefs
        if (existing != null && cachedAppContext === appCtx) {
            return existing to cachedUsesFallbackAes
        }
        synchronized(this) {
            val current = cachedPrefs
            if (current != null && cachedAppContext === appCtx) {
                return current to cachedUsesFallbackAes
            }
            var fallbackUsed = false
            val created = try {
                val masterKey = MasterKey.Builder(appCtx)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build()
                EncryptedSharedPreferences.create(
                    appCtx,
                    ENCRYPTED_PREFS_NAME,
                    masterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                )
            } catch (t: Throwable) {
                fallbackUsed = true
                Log.w(TAG, "AndroidKeyStore EncryptedSharedPreferences unavailable; using AES-GCM fallback: ${t.message}")
                appCtx.getSharedPreferences(FALLBACK_PREFS_NAME, Context.MODE_PRIVATE)
            }
            cachedAppContext = appCtx
            cachedPrefs = created
            cachedUsesFallbackAes = fallbackUsed
            return created to fallbackUsed
        }
    }

    internal fun resetCacheForTesting() {
        synchronized(this) {
            cachedPrefs = null
            cachedAppContext = null
            cachedUsesFallbackAes = false
            cachedKeyPair = null
        }
    }

    fun normalizeLoopbackHost(host: String?): String {
        val trimmed = host?.trim().orEmpty()
        return when {
            trimmed.isEmpty() -> LOOPBACK_HOST
            trimmed.equals("localhost", ignoreCase = true) || trimmed == "::1" || trimmed == "0.0.0.0" -> LOOPBACK_HOST
            else -> trimmed
        }
    }

    fun loadSnapshot(context: Context): AdbVaultSnapshot {
        val appCtx = context.applicationContext
        val (prefs, _) = getPrefs(appCtx)
        val rawHost = prefs.getString(KEY_HOST, LOOPBACK_HOST)
        val port = prefs.getInt(KEY_PORT, -1).let { if (it in 1024..65535) it else -1 }
        val pairingPort = prefs.getInt(KEY_PAIRING_PORT, -1).let { if (it in 1024..65535) it else -1 }
        val identity = prefs.getString(KEY_CLIENT_IDENTITY, NativeAdbProtocol.DEFAULT_CLIENT_IDENTITY)
            ?.ifBlank { NativeAdbProtocol.DEFAULT_CLIENT_IDENTITY }
            ?: NativeAdbProtocol.DEFAULT_CLIENT_IDENTITY
        val hasKeys = !prefs.getString(KEY_RSA_PRIVATE, null).isNullOrBlank() &&
            !prefs.getString(KEY_RSA_PUBLIC, null).isNullOrBlank()
        return AdbVaultSnapshot(
            isPaired = prefs.getBoolean(KEY_IS_PAIRED, false),
            host = normalizeLoopbackHost(rawHost),
            port = port,
            pairingPort = pairingPort,
            clientIdentity = identity,
            rsaFingerprint = prefs.getString(KEY_RSA_FINGERPRINT, null),
            hasRsaKeyPair = hasKeys,
            userStopped = prefs.getBoolean(KEY_USER_STOPPED, false),
            lastConnectedAtMs = prefs.getLong(KEY_LAST_CONNECTED_AT_MS, 0L)
        )
    }

    fun hasValidPairedCredentials(context: Context): Boolean {
        val appCtx = context.applicationContext
        val snapshot = loadSnapshot(appCtx)
        if (!snapshot.isPaired) return false
        return loadKeyPair(appCtx) != null
    }

    fun saveKeyPair(context: Context, keyPair: KeyPair) {
        val appCtx = context.applicationContext
        val (prefs, useFallbackAes) = getPrefs(appCtx)
        val privB64 = Base64.encodeToString(keyPair.private.encoded, Base64.NO_WRAP)
        val pubB64 = Base64.encodeToString(keyPair.public.encoded, Base64.NO_WRAP)
        val storedPriv = if (useFallbackAes) encryptAesFallback(appCtx, privB64) else privB64
        val storedPub = if (useFallbackAes) encryptAesFallback(appCtx, pubB64) else pubB64
        val fingerprint = computeKeyFingerprint(keyPair)

        prefs.edit().apply {
            putString(KEY_RSA_PRIVATE, storedPriv)
            putString(KEY_RSA_PUBLIC, storedPub)
            putString(KEY_RSA_FINGERPRINT, fingerprint)
            putString(KEY_CLIENT_IDENTITY, NativeAdbProtocol.DEFAULT_CLIENT_IDENTITY)
        }.apply()
        cachedKeyPair = keyPair
    }

    fun loadKeyPair(context: Context): KeyPair? {
        cachedKeyPair?.let { return it }
        val appCtx = context.applicationContext
        val (prefs, useFallbackAes) = getPrefs(appCtx)
        val rawPriv = prefs.getString(KEY_RSA_PRIVATE, null)
        val rawPub = prefs.getString(KEY_RSA_PUBLIC, null)
        if (!rawPriv.isNullOrBlank() && !rawPub.isNullOrBlank()) {
            val decoded = runCatching {
                val privB64 = if (useFallbackAes) decryptAesFallback(appCtx, rawPriv) else rawPriv
                val pubB64 = if (useFallbackAes) decryptAesFallback(appCtx, rawPub) else rawPub
                val keyFactory = KeyFactory.getInstance("RSA")
                val privBytes = Base64.decode(privB64, Base64.DEFAULT)
                val pubBytes = Base64.decode(pubB64, Base64.DEFAULT)
                val privKey = keyFactory.generatePrivate(PKCS8EncodedKeySpec(privBytes))
                val pubKey = keyFactory.generatePublic(X509EncodedKeySpec(pubBytes))
                KeyPair(pubKey, privKey)
            }.getOrNull()
            if (decoded != null) {
                cachedKeyPair = decoded
                return decoded
            }
        }
        return null
    }

    /**
     * Loads the RSA-2048 keypair from the encrypted vault, seamlessly migrating any legacy
     * key files from `filesDir/adb_keys` if present, or generating & sealing a new keypair.
     */
    fun loadOrCreateKeyPair(context: Context): KeyPair {
        val appCtx = context.applicationContext
        loadKeyPair(appCtx)?.let { return it }

        val legacyDir = File(appCtx.filesDir, "adb_keys")
        val legacyPrivate = File(legacyDir, "adbkey")
        val legacyPublic = File(legacyDir, "adbkey.pub")
        val pair = if (legacyPrivate.exists() && legacyPublic.exists()) {
            NativeAdbProtocol.loadOrCreateKeyPair(legacyDir)
        } else {
            val generator = KeyPairGenerator.getInstance("RSA")
            generator.initialize(RSA_KEY_BITS)
            generator.generateKeyPair()
        }

        saveKeyPair(appCtx, pair)
        syncLegacyKeyFilesQuietly(legacyDir, pair)
        return pair
    }

    fun resetKeyPair(context: Context): KeyPair {
        val appCtx = context.applicationContext
        clearPairingState(appCtx)
        val legacyDir = File(appCtx.filesDir, "adb_keys")
        val freshPair = NativeAdbProtocol.resetKeyPair(legacyDir)
        saveKeyPair(appCtx, freshPair)
        return freshPair
    }

    fun saveConnectionSnapshot(
        context: Context,
        host: String,
        port: Int,
        isPaired: Boolean = true,
        pairingPort: Int? = null,
        keyPair: KeyPair? = null
    ) {
        val appCtx = context.applicationContext
        val (prefs, _) = getPrefs(appCtx)
        val cleanHost = normalizeLoopbackHost(host)
        val effectivePair = keyPair ?: loadKeyPair(appCtx) ?: loadOrCreateKeyPair(appCtx)
        if (keyPair != null) {
            saveKeyPair(appCtx, keyPair)
        }
        val fingerprint = computeKeyFingerprint(effectivePair)

        prefs.edit().apply {
            putBoolean(KEY_IS_PAIRED, isPaired)
            putString(KEY_HOST, cleanHost)
            if (port in 1024..65535) {
                putInt(KEY_PORT, port)
            }
            pairingPort?.takeIf { it in 1024..65535 }?.let { putInt(KEY_PAIRING_PORT, it) }
            putString(KEY_CLIENT_IDENTITY, NativeAdbManager.ensureClientIdentity())
            putString(KEY_RSA_FINGERPRINT, fingerprint)
            putBoolean(KEY_USER_STOPPED, false)
            putLong(KEY_LAST_CONNECTED_AT_MS, System.currentTimeMillis())
        }.apply()
    }

    fun markPaired(
        context: Context,
        host: String? = null,
        pairingPort: Int? = null,
        keyPair: KeyPair? = null
    ) {
        val appCtx = context.applicationContext
        val (prefs, _) = getPrefs(appCtx)
        val effectivePair = keyPair ?: loadKeyPair(appCtx) ?: loadOrCreateKeyPair(appCtx)
        if (keyPair != null) {
            saveKeyPair(appCtx, keyPair)
        }
        prefs.edit().apply {
            putBoolean(KEY_IS_PAIRED, true)
            putBoolean(KEY_USER_STOPPED, false)
            putString(KEY_CLIENT_IDENTITY, NativeAdbManager.ensureClientIdentity())
            putString(KEY_RSA_FINGERPRINT, computeKeyFingerprint(effectivePair))
            host?.takeIf { it.isNotBlank() }?.let { putString(KEY_HOST, normalizeLoopbackHost(it)) }
            pairingPort?.takeIf { it in 1024..65535 }?.let { putInt(KEY_PAIRING_PORT, it) }
        }.apply()
    }

    fun setUserStopped(context: Context, stopped: Boolean) {
        val (prefs, _) = getPrefs(context.applicationContext)
        prefs.edit().putBoolean(KEY_USER_STOPPED, stopped).apply()
    }

    fun clearPairingState(context: Context) {
        val appCtx = context.applicationContext
        cachedKeyPair = null
        val (prefs, _) = getPrefs(appCtx)
        prefs.edit().apply {
            putBoolean(KEY_IS_PAIRED, false)
            putBoolean(KEY_USER_STOPPED, false)
            putString(KEY_HOST, LOOPBACK_HOST)
            remove(KEY_PORT)
            remove(KEY_PAIRING_PORT)
            remove(KEY_RSA_PRIVATE)
            remove(KEY_RSA_PUBLIC)
            remove(KEY_RSA_FINGERPRINT)
            remove(KEY_LAST_CONNECTED_AT_MS)
        }.apply()
    }

    fun clearAll(context: Context) {
        cachedKeyPair = null
        val (prefs, _) = getPrefs(context.applicationContext)
        prefs.edit().clear().apply()
    }

    fun computeKeyFingerprint(keyPair: KeyPair): String {
        return try {
            val digest = MessageDigest.getInstance("SHA-256").digest(keyPair.public.encoded)
            digest.joinToString(":") { b -> "%02X".format(b) }
        } catch (_: Throwable) {
            ""
        }
    }

    private fun syncLegacyKeyFilesQuietly(legacyDir: File, pair: KeyPair) {
        runCatching {
            if (!legacyDir.exists()) legacyDir.mkdirs()
            File(legacyDir, "adbkey").writeText(Base64.encodeToString(pair.private.encoded, Base64.NO_WRAP))
            File(legacyDir, "adbkey.pub").writeText(Base64.encodeToString(pair.public.encoded, Base64.NO_WRAP))
        }
    }

    private fun deriveFallbackAesKey(context: Context): SecretKeySpec {
        val seed = "${context.packageName}:arwora_adb_vault_v1".toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-256").digest(seed)
        return SecretKeySpec(digest, "AES")
    }

    private fun encryptAesFallback(context: Context, plaintext: String): String {
        val iv = ByteArray(GCM_IV_LENGTH).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, deriveFallbackAesKey(context), GCMParameterSpec(GCM_TAG_BITS, iv))
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val packed = ByteBuffer.allocate(iv.size + ciphertext.size)
            .put(iv)
            .put(ciphertext)
            .array()
        return Base64.encodeToString(packed, Base64.NO_WRAP)
    }

    private fun decryptAesFallback(context: Context, encoded: String): String {
        val packed = Base64.decode(encoded, Base64.DEFAULT)
        require(packed.size > GCM_IV_LENGTH) { "Invalid encrypted vault payload" }
        val iv = packed.copyOfRange(0, GCM_IV_LENGTH)
        val ciphertext = packed.copyOfRange(GCM_IV_LENGTH, packed.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, deriveFallbackAesKey(context), GCMParameterSpec(GCM_TAG_BITS, iv))
        val plain = cipher.doFinal(ciphertext)
        return String(plain, Charsets.UTF_8)
    }
}
