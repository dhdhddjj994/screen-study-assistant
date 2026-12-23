package com.local.screenstudy

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import com.local.screenstudy.storage.SettingsStore
import com.local.screenstudy.storage.cleanKeyInput
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ConnectionSaveTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun pasteTrimsEdgesButNeverJoinsMultipleKeys() {
        assertEquals("demo-key", cleanKeyInput("  demo-key\r\n"))
        for (invalid in listOf(" \r\n", "fake-a\nfake-b", "x".repeat(4097))) {
            val error = assertThrows(StudyException::class.java) { cleanKeyInput(invalid) }
            assertFalse(error.userMessage.contains("fake-a"))
        }
    }

    @Test fun saveOnlyPersistsSettingsAcrossRestartWithoutAnApiClient() = runBlocking {
        val file = folder.root.resolve("settings.preferences_pb")
        val config = AppSettings(baseUrl = "https://example.invalid/v1", model = "test-model", stealthMode = true)
        for (firstRun in listOf(true, false)) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val disk = PreferenceDataStoreFactory.create(scope = scope) { file }
                if (firstRun) disk.edit { it[booleanPreferencesKey("automatic_mode")] = true }
                val store = SettingsStore(disk, scope)
                withTimeout(5000) { store.loaded.first { it } }
                if (firstRun) store.save(config)
                assertEquals(config, store.settings.value)
            } finally {
                scope.coroutineContext.job.cancelAndJoin()
            }
        }
    }
}
