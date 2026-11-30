package com.nuvio.tv.core.profile

import android.security.keystore.KeyPermanentlyInvalidatedException
import android.util.Log
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.nuvio.tv.core.backup.BackupCatalog
import com.nuvio.tv.core.backup.BackupStoreKind
import com.nuvio.tv.core.backup.OnlineBackupDocument
import com.nuvio.tv.core.backup.OnlineRestoreWindow
import java.io.IOException
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class ProtectedProfilePreferences(
    context: Context,
    name: String,
    private val keyAlias: String
) {
    private val preferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val lock = preferences
    private val cipher = ProfilePreferenceCipher(keyAlias)
    private val participatesInRestore = BackupCatalog.spec(BackupStoreKind.PROTECTED, name)?.let {
        OnlineBackupDocument.includes(it, credentials = true)
    } == true

    fun read(profileId: Int): String? = synchronized(lock) {
        val key = "profile.$profileId"
        val value = preferences.getString(key, null) ?: return@synchronized null
        try {
            cipher.open(key, value)
        } catch (error: Exception) {
            Log.w(TAG, "Saved sign-in not read: ${error.javaClass.simpleName}")
            if (isPermanentCredentialFailure(error)) {
                try {
                    edit {
                        if (!preferences.edit().remove(key).commit()) throw IOException("Unable to clear protected credentials")
                    }
                } catch (_: com.nuvio.tv.core.backup.OnlineBackupChanged) {
                    // The restore owns this store until its journal is finalized.
                }
            }
            null
        }
    }

    /** A failed read aborts a backup and leaves the original encrypted value in place. */
    internal fun readForBackup(profileId: Int): String? = synchronized(lock) {
        val key = "profile.$profileId"
        val value = preferences.getString(key, null) ?: return@synchronized null
        cipher.open(key, value)
    }

    fun write(profileId: Int, value: String?) = synchronized(lock) {
        edit {
            val key = "profile.$profileId"
            val editor = preferences.edit()
            if (value == null) {
                editor.remove(key)
            } else {
                editor.putString(key, cipher.seal(key, value))
            }
            if (!editor.commit()) throw IOException("Unable to save protected credentials")
        }
    }

    fun clear() = synchronized(lock) {
        edit {
            if (!preferences.edit().clear().commit()) throw IOException("Unable to clear protected credentials")
        }
    }

    private fun edit(action: () -> Unit) {
        if (participatesInRestore) OnlineRestoreWindow.writeSynchronously(action) else action()
    }
}

/** Common Keystore codec. Durable recovery must propagate decryption failures to its caller. */
internal class ProfilePreferenceCipher(private val keyAlias: String) {
    fun open(key: String, value: String): String {
        val parts = value.split('.', limit = 2)
        require(parts.size == 2)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey(create = false), GCMParameterSpec(128, decode(parts[0])))
        cipher.updateAAD("$keyAlias:$key".toByteArray(Charsets.UTF_8))
        return cipher.doFinal(decode(parts[1])).toString(Charsets.UTF_8)
    }

    fun seal(key: String, value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey(create = true))
        cipher.updateAAD("$keyAlias:$key".toByteArray(Charsets.UTF_8))
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        return "${encode(cipher.iv)}.${encode(encrypted)}"
    }

    private fun secretKey(create: Boolean): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(keyAlias, null) as? SecretKey)?.let { return it }
        if (!create) throw IOException("Protected preferences key unavailable")
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
            generateKey()
        }
    }

    private fun encode(value: ByteArray): String = Base64.encodeToString(value, Base64.NO_WRAP)
    private fun decode(value: String): ByteArray = Base64.decode(value, Base64.NO_WRAP)
}

private const val TAG = "ProtectedPrefs"

/** A one-off keystore error must not cost a sign-in: only a value that can never be read again is removed. */
internal fun isPermanentCredentialFailure(error: Exception): Boolean = when (error) {
    is IllegalArgumentException, is AEADBadTagException, is KeyPermanentlyInvalidatedException -> true
    else -> false
}
