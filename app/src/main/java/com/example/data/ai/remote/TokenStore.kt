package com.example.data.ai.remote

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

object TokenStore {
    private var prefs: android.content.SharedPreferences? = null

    fun init(context: Context) {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        
        prefs = EncryptedSharedPreferences.create(
            context,
            "ghassanstore_secure_tokens_new",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    fun setToken(token: String) {
        prefs?.edit()?.putString("auth_token", token)?.apply()
    }

    fun getToken(): String? {
        return prefs?.getString("auth_token", null)
    }

    fun clearToken() {
        prefs?.edit()?.remove("auth_token")?.apply()
    }
}
