package com.example.privatesafe

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.CipherOutputStream
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

object CryptoManager {
    private const val SALT_SIZE = 16
    private const val IV_SIZE = 16
    private const val ITERATIONS = 65536
    private const val KEY_LENGTH = 256

    fun hashPassword(password: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(password.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private fun deriveKey(password: String, salt: ByteArray): SecretKeySpec {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(password.toCharArray(), salt, ITERATIONS, KEY_LENGTH)
        val secret = factory.generateSecret(spec)
        return SecretKeySpec(secret.encoded, "AES")
    }

    fun encryptStream(input: InputStream, output: OutputStream, password: String) {
        val random = SecureRandom()
        val salt = ByteArray(SALT_SIZE).also { random.nextBytes(it) }
        val iv = ByteArray(IV_SIZE).also { random.nextBytes(it) }

        output.write(salt)
        output.write(iv)

        val key = deriveKey(password, salt)
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, IvParameterSpec(iv))

        CipherOutputStream(output, cipher).use { cos ->
            input.copyTo(cos, bufferSize = 8192)
        }
    }

    fun decryptFileToStream(encryptedFile: File, output: OutputStream, password: String) {
        encryptedFile.inputStream().use { fis ->
            val salt = ByteArray(SALT_SIZE)
            val iv = ByteArray(IV_SIZE)
            if (fis.read(salt) != SALT_SIZE || fis.read(iv) != IV_SIZE) {
                throw IllegalStateException("Пошкоджений файл")
            }

            val key = deriveKey(password, salt)
            val cipher = Cipher.getInstance("AES/CTR/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, IvParameterSpec(iv))

            CipherInputStream(fis, cipher).use { cis ->
                cis.copyTo(output, bufferSize = 8192)
            }
        }
    }
}

