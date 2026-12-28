package com.colamusic.core.network

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.colamusic.core.common.Logx
import java.io.File
import java.security.KeyStore

/**
 * Safely opens an [EncryptedSharedPreferences] file, recovering from corrupted
 * Android Keystore entries or restored backups instead of entering a startup
 * crash loop (`AEADBadTagException` / `KeyStoreException`).
 */
internal object SecurePrefs {

    fun open(context: Context, prefFileName: String): SharedPreferences {
        return try {
            createEncrypted(context, prefFileName)
        } catch (e: Exception) {
            Logx.e("prefs", "EncryptedSharedPreferences corrupted for $prefFileName; resetting", e)
            deletePrefsFile(context, prefFileName)
            try {
                createEncrypted(context, prefFileName)
            } catch (retryError: Exception) {
                Logx.e("prefs", "Keystore retry failed for $prefFileName; resetting MasterKey", retryError)
                deleteMasterKey()
                deletePrefsFile(context, prefFileName)
                runCatching { createEncrypted(context, prefFileName) }
                    .getOrElse { fallbackError ->
                        Logx.e("prefs", "Falling back to private SharedPreferences for $prefFileName", fallbackError)
                        context.getSharedPreferences("${prefFileName}_fallback", Context.MODE_PRIVATE)
                    }
            }
        }
    }

    private fun createEncrypted(context: Context, prefFileName: String): SharedPreferences {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            context,
            prefFileName,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    private fun deletePrefsFile(context: Context, prefFileName: String) {
        runCatching { context.deleteSharedPreferences(prefFileName) }
        runCatching {
            val file = File(context.applicationInfo.dataDir, "shared_prefs/$prefFileName.xml")
            if (file.exists()) file.delete()
        }
    }

    private fun deleteMasterKey() {
        runCatching {
            val ks = KeyStore.getInstance("AndroidKeyStore")
            ks.load(null)
            if (ks.containsAlias(MasterKey.DEFAULT_MASTER_KEY_ALIAS)) {
                ks.deleteEntry(MasterKey.DEFAULT_MASTER_KEY_ALIAS)
            }
        }
    }
}
