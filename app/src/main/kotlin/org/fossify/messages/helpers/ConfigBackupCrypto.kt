package org.fossify.messages.helpers

import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Portable password-based AES-256-GCM encryption for cross-device configuration backups (`.sfenc`).
 *
 * Unlike Android Keystore ciphertexts (which are hardware-bound to a single device), `.sfenc` uses
 * PBKDF2-HMAC-SHA256 (100,000 iterations + 16-byte random salt) + AES-256-GCM (12-byte IV, 128-bit tag)
 * so users can safely store backups in cloud drives or transfer them across phones without exposing
 * plaintext webhook tokens or email passwords.
 */
object ConfigBackupCrypto {
    private const val ENVELOPE_TYPE = "sms_forwarder_encrypted_backup"
    private const val CURRENT_VERSION = 1
    private const val KDF_ALGO = "PBKDF2WithHmacSHA256"
    private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
    private const val ITERATIONS = 100_000
    private const val KEY_BITS = 256
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val GCM_TAG_BITS = 128

    private const val MAX_DECRYPT_INPUT_CHARS = 16 * 1024 * 1024

    fun isEncryptedBackup(raw: String): Boolean {
        val trimmed = raw.trimStart()
        if (!trimmed.startsWith("{")) return false
        val head = if (trimmed.length > 4096) trimmed.substring(0, 4096) else trimmed
        if (!head.contains(ENVELOPE_TYPE)) return false
        return runCatching {
            val obj = JSONObject(trimmed.trimEnd())
            obj.optString("format") == ENVELOPE_TYPE && obj.optInt("encryptedBackupVersion", 0) >= 1
        }.getOrDefault(false)
    }

    fun encrypt(plainJson: String, password: String): String {
        val cleanPassword = password.trim()
        require(cleanPassword.length >= 8) { "备份加密口令至少需要 8 个字符" }
        val rng = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also(rng::nextBytes)
        val iv = ByteArray(IV_BYTES).also(rng::nextBytes)
        val key = deriveKey(cleanPassword, salt, ITERATIONS)
        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val aad = "$ENVELOPE_TYPE:v$CURRENT_VERSION".toByteArray(StandardCharsets.UTF_8)
        cipher.updateAAD(aad)
        val ciphertext = cipher.doFinal(plainJson.toByteArray(StandardCharsets.UTF_8))
        return JSONObject()
            .put("format", ENVELOPE_TYPE)
            .put("encryptedBackupVersion", CURRENT_VERSION)
            .put("kdf", KDF_ALGO)
            .put("iterations", ITERATIONS)
            .put("salt", Base64.getEncoder().encodeToString(salt))
            .put("iv", Base64.getEncoder().encodeToString(iv))
            .put("ciphertext", Base64.getEncoder().encodeToString(ciphertext))
            .toString(2)
    }

    fun decrypt(encryptedJson: String, password: String): String {
        require(encryptedJson.length <= MAX_DECRYPT_INPUT_CHARS) { "加密备份文件体积超过安全上限" }
        val cleanPassword = password.trim()
        require(cleanPassword.isNotEmpty() || password.isNotEmpty()) { "请输入备份解密口令" }
        val obj = JSONObject(encryptedJson.trim())
        require(obj.optString("format") == ENVELOPE_TYPE) { "不是有效的加密备份文件" }
        val version = obj.optInt("encryptedBackupVersion", 0)
        require(version == CURRENT_VERSION) { "不支持的加密备份版本：$version" }
        val iterations = obj.optInt("iterations", ITERATIONS).coerceIn(10_000, 500_000)
        val salt = Base64.getDecoder().decode(obj.getString("salt"))
        val iv = Base64.getDecoder().decode(obj.getString("iv"))
        val ciphertext = Base64.getDecoder().decode(obj.getString("ciphertext"))
        require(salt.size >= 8 && iv.size == IV_BYTES) { "加密备份头参数损坏" }
        val candidates = if (password != cleanPassword && cleanPassword.isNotEmpty()) {
            listOf(cleanPassword, password)
        } else {
            listOf(cleanPassword.ifEmpty { password })
        }
        val aad = "$ENVELOPE_TYPE:v$version".toByteArray(StandardCharsets.UTF_8)
        for (candidate in candidates) {
            val key = deriveKey(candidate, salt, iterations)
            val result = runCatching {
                val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
                cipher.updateAAD(aad)
                String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8)
            }.getOrNull()
            if (result != null) return result
        }
        throw IllegalArgumentException("口令错误或加密备份文件已损坏")
    }

    private fun deriveKey(password: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, KEY_BITS)
        return try {
            val secret = SecretKeyFactory.getInstance(KDF_ALGO).generateSecret(spec).encoded
            SecretKeySpec(secret, "AES")
        } finally {
            spec.clearPassword()
        }
    }
}
