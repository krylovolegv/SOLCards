package com.lightnotes.app.platform

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.lightnotes.app.data.dataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

class DeviceIdentityProvider private constructor(private val context: Context) {

    private val KEY_DEVICE_ID = stringPreferencesKey("sync_device_id")
    private val idMutex = Mutex()

    @Volatile
    private var cachedDeviceId: String? = null

    suspend fun getOrGenerateDeviceId(): String {
        cachedDeviceId?.let { return it }

        return idMutex.withLock {
            cachedDeviceId?.let { return@withLock it }

            val prefs = context.dataStore.data.first()
            val existing = prefs[KEY_DEVICE_ID]
            if (!existing.isNullOrBlank()) {
                cachedDeviceId = existing
                return@withLock existing
            }

            val newId = UUID.randomUUID().toString()
            context.dataStore.edit { it[KEY_DEVICE_ID] = newId }
            cachedDeviceId = newId
            newId
        }
    }

    companion object {
        @Volatile
        private var INSTANCE: DeviceIdentityProvider? = null

        fun getInstance(context: Context): DeviceIdentityProvider {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: DeviceIdentityProvider(context.applicationContext).also {
                    INSTANCE = it
                }
            }
        }
    }
}
