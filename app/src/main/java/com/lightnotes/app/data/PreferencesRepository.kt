package com.lightnotes.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "lightnotes_preferences")

class PreferencesRepository private constructor(private val context: Context) {

    companion object {
        val KEY_THEME_MODE = intPreferencesKey("theme_mode") // 0=system, 1=light, 2=dark
        val KEY_BIOMETRIC_LOCK_ENABLED = booleanPreferencesKey("biometric_lock_enabled")
        val KEY_AI_ENDPOINT = stringPreferencesKey("ai_endpoint")
        val KEY_AI_MODEL = stringPreferencesKey("ai_model")
        val KEY_AI_API_KEY = stringPreferencesKey("ai_api_key")

        @Volatile
        private var INSTANCE: PreferencesRepository? = null

        fun getInstance(context: Context): PreferencesRepository {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: PreferencesRepository(context.applicationContext).also {
                    INSTANCE = it
                }
            }
        }
    }

    val themeModeFlow: Flow<Int> = context.dataStore.data.map { prefs ->
        prefs[KEY_THEME_MODE] ?: 0
    }

    suspend fun setThemeMode(mode: Int) {
        context.dataStore.edit { it[KEY_THEME_MODE] = mode }
    }

    val biometricLockEnabledFlow: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_BIOMETRIC_LOCK_ENABLED] ?: false
    }

    suspend fun setBiometricLockEnabled(enabled: Boolean) {
        context.dataStore.edit { it[KEY_BIOMETRIC_LOCK_ENABLED] = enabled }
    }

    // Zero-SDK BYOK AI preferences
    val aiEndpointFlow: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_AI_ENDPOINT] ?: "https://api.openai.com/v1/chat/completions"
    }

    suspend fun setAiEndpoint(endpoint: String) {
        context.dataStore.edit { it[KEY_AI_ENDPOINT] = endpoint }
    }

    val aiModelFlow: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_AI_MODEL] ?: "gpt-4o-mini"
    }

    suspend fun setAiModel(model: String) {
        context.dataStore.edit { it[KEY_AI_MODEL] = model }
    }

    val aiApiKeyFlow: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_AI_API_KEY] ?: ""
    }

    suspend fun setAiApiKey(apiKey: String) {
        context.dataStore.edit { it[KEY_AI_API_KEY] = apiKey }
    }
}
