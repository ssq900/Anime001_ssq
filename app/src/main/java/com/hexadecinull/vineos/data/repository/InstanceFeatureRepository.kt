package com.hexadecinull.vineos.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.hexadecinull.vineos.data.models.AdbConfig
import com.hexadecinull.vineos.data.models.DeviceKind
import com.hexadecinull.vineos.data.models.DeviceMappingMode
import com.hexadecinull.vineos.data.models.RecoveryPackage
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json

private val Context.featureDataStore: DataStore<Preferences> by preferencesDataStore(name = "vineos_instance_features")

@Singleton
class InstanceFeatureRepository @Inject constructor(@ApplicationContext private val context: Context) {
    private val store = context.featureDataStore
    private val json = Json { ignoreUnknownKeys = true }

    private object Keys {
        val DEVICE_MAPPINGS = stringPreferencesKey("device_mappings")
        val ADB_CONFIGS = stringPreferencesKey("adb_configs")
        val RECOVERY_PACKAGES = stringPreferencesKey("recovery_packages")
    }

    fun deviceMappings(instanceId: String): Flow<Map<DeviceKind, DeviceMappingMode>> = store.data
        .catchIO()
        .map { prefs ->
            val all = decode<Map<String, Map<String, String>>>(prefs[Keys.DEVICE_MAPPINGS]) ?: emptyMap()
            val stored = all[instanceId].orEmpty()
            DeviceKind.entries.associateWith { kind ->
                stored[kind.key]?.let { key -> DeviceMappingMode.entries.find { it.key == key } } ?: DeviceMappingMode.VIRTUAL
            }
        }

    suspend fun setDeviceMapping(instanceId: String, kind: DeviceKind, mode: DeviceMappingMode) {
        store.edit { prefs ->
            val all = decode<Map<String, Map<String, String>>>(prefs[Keys.DEVICE_MAPPINGS])?.toMutableMap() ?: mutableMapOf()
            val current = all[instanceId]?.toMutableMap() ?: mutableMapOf()
            current[kind.key] = mode.key
            all[instanceId] = current
            prefs[Keys.DEVICE_MAPPINGS] = json.encodeToString(all)
        }
    }

    fun adbConfig(instanceId: String): Flow<AdbConfig> = store.data
        .catchIO()
        .map { prefs ->
            val all = decode<Map<String, AdbConfig>>(prefs[Keys.ADB_CONFIGS]) ?: emptyMap()
            all[instanceId] ?: AdbConfig()
        }

    suspend fun setAdbConfig(instanceId: String, config: AdbConfig) {
        store.edit { prefs ->
            val all = decode<Map<String, AdbConfig>>(prefs[Keys.ADB_CONFIGS])?.toMutableMap() ?: mutableMapOf()
            all[instanceId] = config
            prefs[Keys.ADB_CONFIGS] = json.encodeToString(all)
        }
    }

    fun recoveryPackages(instanceId: String): Flow<List<RecoveryPackage>> = store.data
        .catchIO()
        .map { prefs ->
            val all = decode<Map<String, List<RecoveryPackage>>>(prefs[Keys.RECOVERY_PACKAGES]) ?: emptyMap()
            all[instanceId].orEmpty()
        }

    suspend fun saveRecoveryPackages(instanceId: String, packages: List<RecoveryPackage>) {
        store.edit { prefs ->
            val all = decode<Map<String, List<RecoveryPackage>>>(prefs[Keys.RECOVERY_PACKAGES])?.toMutableMap() ?: mutableMapOf()
            all[instanceId] = packages
            prefs[Keys.RECOVERY_PACKAGES] = json.encodeToString(all)
        }
    }

    private inline fun <reified T> decode(raw: String?): T? {
        if (raw.isNullOrBlank()) return null
        return runCatching { json.decodeFromString<T>(raw) }.getOrNull()
    }

    private fun Flow<Preferences>.catchIO() = catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
}
