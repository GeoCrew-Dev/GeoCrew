package org.geocrew.storage

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.CipherOutputStream
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The files an online project leaves on the phone while it is closed (ADR
 * 0018), sealed one by one with AES-GCM under a key the Android Keystore
 * keeps and never gives out: they read only through this app on this phone.
 * One file at a time, so memory stays within the largest of them.
 */
internal object Sealing {
    /** What a sealed file's name ends with, after its own. */
    const val SUFFIX = ".sealed"

    private const val ALIAS = "geocrew-online-v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val TAG_BITS = 128

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    /** Whether [file] is a sealed one. */
    fun sealed(file: File): Boolean = file.name.endsWith(SUFFIX)

    /**
     * [file] sealed as [file].sealed, written under another name first, and
     * the plain file deleted. The nonce comes first, after its length.
     */
    fun seal(file: File) {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val target = File(file.path + SUFFIX)
        val part = File(target.path + ".part")
        part.outputStream().use { out ->
            out.write(cipher.iv.size)
            out.write(cipher.iv)
            CipherOutputStream(out, cipher).use { sealed -> file.inputStream().use { it.copyTo(sealed) } }
        }
        // On the disk before the plain file goes: power lost just after must not leave half a sealed file and no plain one.
        flush(part)
        check(part.renameTo(target) || (target.delete() && part.renameTo(target))) { "cannot seal $file" }
        check(file.delete()) { "cannot delete $file once sealed" }
    }

    /** [bytes] sealed into [target] (its name ending in [SUFFIX]), written under another name first. */
    fun write(bytes: ByteArray, target: File) {
        require(sealed(target)) { "$target is not named as sealed" }
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        target.parentFile?.mkdirs()
        val part = File(target.path + ".part")
        part.outputStream().use { out ->
            out.write(cipher.iv.size)
            out.write(cipher.iv)
            CipherOutputStream(out, cipher).use { it.write(bytes) }
        }
        flush(part)
        check(part.renameTo(target) || (target.delete() && part.renameTo(target))) { "cannot seal $target" }
    }

    // The file's content written through to the disk (fsync on a descriptor of its own: the stream that wrote it is closed).
    private fun flush(file: File) = java.io.RandomAccessFile(file, "rw").use { it.fd.sync() }

    /** Sealed file [file] read back into memory, left as it is: for small ones only. */
    fun read(file: File): ByteArray = file.inputStream().use { input ->
        val iv = ByteArray(input.read()).also { check(input.read(it) == it.size) { "$file is cut short" } }
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, iv)) }
        CipherInputStream(input, cipher).use { it.readBytes() }
    }

    /**
     * Sealed file [file] read back into its plain name, written under another
     * name first, and the sealed one deleted. One altered, or sealed on
     * another phone, fails to read.
     */
    fun unseal(file: File) {
        require(sealed(file)) { "$file is not sealed" }
        val target = File(file.path.removeSuffix(SUFFIX))
        val part = File(target.path + ".part")
        file.inputStream().use { input ->
            val iv = ByteArray(input.read()).also { check(input.read(it) == it.size) { "$file is cut short" } }
            val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, iv)) }
            part.outputStream().use { out -> CipherInputStream(input, cipher).use { it.copyTo(out) } }
        }
        // On the disk before the sealed file goes, as in seal: power lost just after must leave one whole copy.
        flush(part)
        check(part.renameTo(target) || (target.delete() && part.renameTo(target))) { "cannot unseal $file" }
        check(file.delete()) { "cannot delete $file once unsealed" }
    }
}
