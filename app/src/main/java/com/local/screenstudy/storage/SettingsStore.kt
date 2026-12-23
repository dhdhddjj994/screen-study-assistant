package com.local.screenstudy.storage

import android.content.Context
import androidx.datastore.preferences.core.Preferences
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

    suspend fun save(value: AppSettings) = update { value }

    // Always patch the latest persisted values, including when a connection test finishes late.
    suspend fun update(transform: (AppSettings) -> AppSettings) {
        dataStore.edit { p ->
            val value = transform(decode(p))
            p[base] = value.baseUrl; p[model] = value.model; p[vision] = value.visionVerified
            p[copy] = value.autoCopy; p[consent] = value.consentOrigin
            p[volumeShortcut] = value.volumeKeyShortcut
            p[rootMethod] = value.rootMethod
            p[rootFirst] = value.rootFirst
            p[stealthMode] = value.stealthMode
        }
    }
}
