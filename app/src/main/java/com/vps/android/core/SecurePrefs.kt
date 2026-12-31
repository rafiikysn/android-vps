package com.vps.android.core

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * EncryptedSharedPreferences can throw when the Android Keystore key no longer matches the
 * ciphertext (for example after a package reinstall, a restored data copy, or a keystore reset).
 * That used to crash the app in Application.onCreate. Retry once with a clean file so a broken
 * encrypted store degrades to defaults instead of taking the whole app down.
 */
object SecurePrefs {
    fun open(ctx: Context, name: String): SharedPreferences {
        fun build(): SharedPreferences {
            val key = MasterKey.Builder(ctx)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            return EncryptedSharedPreferences.create(
                ctx,
                name,
                key,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        }
        return try {
            build()
        } catch (_: Throwable) {
            runCatching { ctx.deleteSharedPreferences(name) }
            try {
                build()
            } catch (_: Throwable) {
                // Last resort: keep the app usable. A fresh install will use the encrypted store.
                ctx.getSharedPreferences(name + "_fallback", Context.MODE_PRIVATE)
            }
        }
    }
}
