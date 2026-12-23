package com.local.screenstudy.storage

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.local.screenstudy.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

private val Context.settingsDataStore by preferencesDataStore("settings")

class SettingsStore(context: Context, scope: CoroutineScope) {
    private val dataStore = context.settingsDataStore
    private val mutable = MutableStateFlow(AppSettings())
    val settings = mutable.asStateFlow()
    private val loadedState = MutableStateFlow(false)
    val loaded = loadedState.asStateFlow()
    private val base = stringPreferencesKey("base_url")
    private val model = stringPreferencesKey("model")
    private val vision = booleanPreferencesKey("vision_verified")
    private val copy = booleanPreferencesKey("auto_copy")
    private val consent = stringPreferencesKey("consent_origin")
    private val automatic = booleanPreferencesKey("automatic_mode")
    private val volumeShortcut = booleanPreferencesKey("volume_key_shortcut")
    private val rootMethod = stringPreferencesKey("root_method")
    private val rootFirst = booleanPreferencesKey("root_first")
    private val stealthMode = booleanPreferencesKey("stealth_mode")

    init {
        scope.launch {
            dataStore.data.catch { loadedState.value = true }.collect { p ->
                mutable.value = AppSettings(p[base] ?: "https://api.deepseek.com", p[model] ?: "deepseek-flash", p[vision] ?: false, p[copy] ?: true, p[consent] ?: "", p[automatic] ?: false, p[volumeShortcut] ?: true, p[rootMethod] ?: "PNG", p[rootFirst] ?: true, p[stealthMode] ?: false)
                loadedState.value = true
            }
        }
    }

    suspend fun save(value: AppSettings) {
        dataStore.edit { p ->
            p[base] = value.baseUrl; p[model] = value.model; p[vision] = value.visionVerified
            p[copy] = value.autoCopy; p[consent] = value.consentOrigin
            p[automatic] = value.automaticMode
            p[volumeShortcut] = value.volumeKeyShortcut
            p[rootMethod] = value.rootMethod
            p[rootFirst] = value.rootFirst
            p[stealthMode] = value.stealthMode
        }
        mutable.value = value
    }
}
