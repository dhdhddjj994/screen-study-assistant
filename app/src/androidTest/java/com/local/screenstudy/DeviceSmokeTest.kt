package com.local.screenstudy

import android.content.Context
import android.graphics.BitmapFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.local.screenstudy.capture.ContentPreparer
import com.local.screenstudy.storage.CredentialStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeviceSmokeTest {
    private val context=ApplicationProvider.getApplicationContext<Context>()
    @Test fun keystoreEncryptsAndIsolatesCredentialsByOrigin() {
        val store=CredentialStore(context)
        val url="https://instrumentation.invalid"
        val secret="synthetic-device-test-key"
        try {
            store.save(url,secret)
            assertEquals(secret,store.read("$url/v1"))
            assertFalse(store.hasKey("https://different.invalid"))
            assertFalse(store.hasKey("$url:8443"))
            val file=java.io.File(context.applicationInfo.dataDir,"shared_prefs/credentials.xml")
            assertFalse(file.readText().contains(secret))
        } finally {store.delete(url)}
    }
    @Test fun bundledOcrReadsSyntheticImageWithoutCloudApi()=runBlocking {
        val bitmap=context.assets.open("vision-probe.png").use {BitmapFactory.decodeStream(it)}
        try {
            assertFalse(ContentPreparer.looksBlank(bitmap))
            val text=ContentPreparer.ocr(bitmap)
            assertTrue("Synthetic OCR should contain both digits",text.contains("6")&&text.contains("7"))
            assertTrue(ContentPreparer.imageData(bitmap).startsWith("data:image/png;base64,"))
        } finally {bitmap.recycle()}
    }
}
