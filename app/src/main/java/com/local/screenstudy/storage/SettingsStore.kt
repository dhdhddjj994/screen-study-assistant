package com.local.screenstudy.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.local.screenstudy.AppSettings
import com.local.screenstudy.StudyException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

private val Context.settingsDataStore by preferencesDataStore("settings")

class SettingsStore internal constructor(private val dataStore: DataStore<Preferences>, scope: CoroutineScope) {
    constructor(context: Context, scope: CoroutineScope) : this(context.settingsDataStore, scope)
    private val mutable = MutableStateFlow(AppSettings())
    val settings = mutable.asStateFlow()
    private val loadedState = MutableStateFlow(false)
    val loaded = loadedState.asStateFlow()
    private val base = stringPreferencesKey("base_url")
    private val model = stringPreferencesKey("model")
    private val vision = booleanPreferencesKey("vision_verified")
    private val copy = booleanPreferencesKey("auto_copy")
    private val consent = stringPreferencesKey("consent_origin")
    private val volumeShortcut = booleanPreferencesKey("volume_key_shortcut")
    private val rootMethod = stringPreferencesKey("root_method")
    private val rootFirst = booleanPreferencesKey("root_first")
    private val stealthMode = booleanPreferencesKey("stealth_mode")

    init {
        scope.launch {
            dataStore.data.catch { loadedState.value = true }.collect { p ->
                mutable.value = decode(p)
                loadedState.value = true
            }
        }
    }

    private fun decode(p: Preferences) = AppSettings(
        baseUrl = p[base] ?: AppSettings().baseUrl,
        model = p[model] ?: AppSettings().model,
        visionVerified = p[vision] ?: false,
        autoCopy = p[copy] ?: true,
        consentOrigin = p[consent] ?: "",
        volumeKeyShortcut = p[volumeShortcut] ?: true,
        rootMethod = p[rootMethod] ?: "PNG",
        rootFirst = p[rootFirst] ?: true,
        stealthMode = p[stealthMode] ?: false,
    )

    suspend fun save(value: AppSettings) {
        // As in 0.6.2, a complete save does not need to decode the old preferences.
        try {
            dataStore.edit { p -> write(p, value) }
            mutable.value = value
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            throw StudyException("本机保存连接设置失败，请检查手机可用存储空间后重试")
        }
    }

    // Independent switches still patch only their own setting.
    suspend fun update(transform: (AppSettings) -> AppSettings) {
        dataStore.edit { p -> write(p, transform(decode(p))) }
    }

    private fun write(p: MutablePreferences, value: AppSettings) {
        p[base] = value.baseUrl
        p[model] = value.model
        p[vision] = value.visionVerified
        p[copy] = value.autoCopy
        p[consent] = value.consentOrigin
        p[volumeShortcut] = value.volumeKeyShortcut
        p[rootMethod] = value.rootMethod
        p[rootFirst] = value.rootFirst
        p[stealthMode] = value.stealthMode
    }
}
