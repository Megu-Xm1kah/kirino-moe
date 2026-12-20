package ai.antigem.data.security

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

/**
 * The one place a secret is sealed at rest with an Android Keystore key (the TEE, or StrongBox when the phone and the
 * key allow it): the key material never leaves the chip, so the stored text alone is useless.
 *
 * Every feature keeps its own Keystore [Slot] (an alias plus the [Policy] that alias was made with): an alias and its
 * policy are part of the stored data, and changing either makes every blob saved under it unreadable. New values are
 * written in one format, [PREFIX] + Base64(iv + ciphertext); values saved before this store are read through
 * [Legacy], which is the format each feature used (plain text for [Legacy.PLAINTEXT], a bare Base64 IV + ciphertext
 * for [Legacy.RAW_BLOB]).
 *
 * Nothing here throws on a value it cannot read: [decrypt], [decryptBytes], [seal] and [open] return null instead, and
 * a caller keeps its old value or its default rather than crashing or losing the secret.
 */
internal object SecretStore {
    private const val TAG = "SecretStore"
    private const val KEYSTORE = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val PREFIX = "enc:v1:"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    /**
     * What a Keystore key may do. The two shipped kinds are a wrap key with no user authentication and a key the chip
     * only uses after a real authentication; the PIN's HMAC key is the third.
     */
    sealed interface Policy {
        /** AES/GCM wrap key with no user authentication: any code running as the app can use it. */
        data object NoAuthWrap : Policy

        /**
         * AES/GCM key the chip uses only right after a strong biometric touch (no "unlocked for N seconds" window),
         * invalidated for good when a fingerprint is added. Made in StrongBox when possible, else the TEE.
         */
        data object BiometricPerUse : Policy

        /**
         * HMAC-SHA256 key with a use limit the chip enforces ([maxUses]): every use is one guess, and the key is gone
         * after the last one. Made in StrongBox when possible, else the TEE.
         */
        data class UsageLimitedHmac(val maxUses: Int) : Policy
    }

    /** One feature's key: its Keystore [alias] and the [policy] that alias was made with. */
    class Slot(val alias: String, val policy: Policy)

    /** How a value saved before this store is read when it does not start with [PREFIX]. */
    enum class Legacy {
        /** The value is the secret itself (SecretAtRest). */
        PLAINTEXT,

        /** The value is a bare Base64 IV + ciphertext blob (Cloud Desktop, mini app keys). */
        RAW_BLOB,
    }

    private val lock = Any()
    private val cachedKeys = HashMap<String, SecretKey>()

    /** Whether [value] was written by this store (as opposed to a legacy plain or raw blob). */
    fun isSealed(value: String?): Boolean = value?.startsWith(PREFIX) == true

    /**
     * The key at [slot]'s alias, or null when it is gone and [create] is false. With [create] true a missing key is
     * made from the slot's policy; an existing key is never changed (the policy only shapes new keys).
     */
    fun key(slot: Slot, create: Boolean = true): SecretKey? {
        synchronized(lock) { cachedKeys[slot.alias] }?.let { return it }
        synchronized(lock) {
            cachedKeys[slot.alias]?.let { return it }
            val stored = runCatching {
                KeyStore.getInstance(KEYSTORE).apply { load(null) }.getKey(slot.alias, null) as? SecretKey
            }.getOrNull()
            if (stored != null) {
                cachedKeys[slot.alias] = stored
                return stored
            }
            if (!create) return null
            val made = make(slot)
            cachedKeys[slot.alias] = made
            return made
        }
    }

    private fun make(slot: Slot): SecretKey = when (val policy = slot.policy) {
        Policy.NoAuthWrap -> KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(
                    slot.alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setRandomizedEncryptionRequired(true)
                    .build()
            )
            generateKey()
        }

        Policy.BiometricPerUse -> strongBoxFirst(slot.alias) { strongBox ->
            val builder = KeyGenParameterSpec.Builder(
                slot.alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(true)
                .setInvalidatedByBiometricEnrollment(true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                builder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
            }
            if (strongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) builder.setIsStrongBoxBacked(true)
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply { init(builder.build()) }.generateKey()
        }

        is Policy.UsageLimitedHmac -> strongBoxFirst(slot.alias) { strongBox ->
            val builder = KeyGenParameterSpec.Builder(slot.alias, KeyProperties.PURPOSE_SIGN)
                .setDigests(KeyProperties.DIGEST_SHA256)
            // usage limits are enforced by the Keystore from API 31; older devices keep the key uncapped
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) builder.setMaxUsageCount(policy.maxUses)
            if (strongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) builder.setIsStrongBoxBacked(true)
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, KEYSTORE).apply { init(builder.build()) }.generateKey()
        }
    }

    /**
     * Tries a StrongBox key first and falls back to the TEE: phones without a security chip of that kind, or that claim
     * one but fail to make the key there, must still get a working key.
     */
    private inline fun strongBoxFirst(alias: String, make: (Boolean) -> SecretKey): SecretKey = try {
        make(true)
    } catch (e: Exception) {
        Log.w(TAG, "StrongBox key failed for $alias, using the TEE: ${e.javaClass.simpleName}")
        runCatching { KeyStore.getInstance(KEYSTORE).apply { load(null) }.deleteEntry(alias) }
        make(false)
    }

    /**
     * A Cipher for [slot] in [mode], for the keys that are handed to a system dialog instead of sealing a stored value
     * (the fingerprint key): [iv] is required to decrypt. Null only when the key is gone; a key that cannot be used
     * (a new fingerprint was added, the PIN's uses ran out) throws the Keystore exception the caller handles.
     */
    fun cipher(slot: Slot, mode: Int, iv: ByteArray? = null): Cipher? {
        val key = key(slot, create = mode == Cipher.ENCRYPT_MODE) ?: return null
        return Cipher.getInstance(TRANSFORMATION).apply {
            if (mode == Cipher.DECRYPT_MODE && iv != null) init(mode, key, GCMParameterSpec(TAG_BITS, iv))
            else init(mode, key)
        }
    }

    /** IV + ciphertext of [plain] under [slot]'s key, or null when no key can be made or used. */
    fun seal(slot: Slot, plain: ByteArray): ByteArray? = runCatching {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key(slot, create = true) ?: error("No Keystore key"))
        val iv = cipher.iv
        check(iv.size == IV_BYTES)
        iv + cipher.doFinal(plain)
    }.getOrNull()

    /** [plain] sealed and formatted as stored text, or null when it cannot be sealed. */
    fun encrypt(slot: Slot, plain: String): String? = encryptBytes(slot, plain.toByteArray(Charsets.UTF_8))

    /** [plain] sealed and formatted as stored text, or null when it cannot be sealed. */
    fun encryptBytes(slot: Slot, plain: ByteArray): String? =
        seal(slot, plain)?.let { PREFIX + Base64.encodeToString(it, Base64.NO_WRAP) }

    /** IV + ciphertext of [blob] opened under [slot]'s key, or null when it cannot be read. */
    fun open(slot: Slot, blob: ByteArray): ByteArray? = runCatching {
        require(blob.size > IV_BYTES)
        val key = key(slot, create = false) ?: return@runCatching null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, blob, 0, IV_BYTES))
        cipher.doFinal(blob, IV_BYTES, blob.size - IV_BYTES)
    }.getOrNull()

    /** [value] opened, or null when it cannot be read. */
    fun decrypt(slot: Slot, value: String?, legacy: Legacy): String? =
        decryptBytes(slot, value, legacy)?.toString(Charsets.UTF_8)

    /**
     * [value] opened: a value this store wrote, or a value saved before it in [legacy]'s format. Null when [value] is
     * null, the key is gone, or the text was changed: the caller keeps its default.
     */
    fun decryptBytes(slot: Slot, value: String?, legacy: Legacy): ByteArray? {
        if (value == null) return null
        if (isSealed(value)) {
            val blob = runCatching { Base64.decode(value.removePrefix(PREFIX), Base64.NO_WRAP) }.getOrNull() ?: return null
            return open(slot, blob)
        }
        return when (legacy) {
            Legacy.PLAINTEXT -> value.toByteArray(Charsets.UTF_8)
            Legacy.RAW_BLOB -> runCatching { Base64.decode(value, Base64.NO_WRAP) }.getOrNull()?.let { open(slot, it) }
        }
    }

    /** What the chip says about [slot]'s key (its policy checks), or null when there is no key or it can't tell. */
    fun keyInfo(slot: Slot): KeyInfo? {
        val key = key(slot, create = false) ?: return null
        return try {
            SecretKeyFactory.getInstance(key.algorithm, KEYSTORE).getKeySpec(key, KeyInfo::class.java) as? KeyInfo
        } catch (e: Exception) {
            Log.w(TAG, "Key info unreadable for ${slot.alias}: ${e.javaClass.simpleName}")
            null
        }
    }

    /** Drops [slot]'s key: everything sealed with it can no longer be read. */
    fun delete(slot: Slot) {
        synchronized(lock) {
            cachedKeys.remove(slot.alias)
            runCatching { KeyStore.getInstance(KEYSTORE).apply { load(null) }.deleteEntry(slot.alias) }
        }
    }

    /** Drops every key whose alias [match]es (one feature's keys, for "delete everything"). */
    fun deleteWhere(match: (String) -> Boolean) {
        synchronized(lock) {
            cachedKeys.keys.filter(match).toList().forEach { cachedKeys.remove(it) }
            runCatching {
                val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
                store.aliases().toList().filter(match).forEach { store.deleteEntry(it) }
            }
        }
    }
}
