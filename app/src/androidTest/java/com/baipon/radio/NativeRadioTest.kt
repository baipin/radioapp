
package com.baipon.radio

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class NativeRadioTest {
    @Test
    fun parsesStartupBackgroundOnAndroid() {
        val html = """<style>body::before { background: url('img/winter.jpg') center/cover; }</style>"""
        assertEquals("https://radio.baipon.com/img/winter.jpg", WebCatalog.background(html))
    }

    @Test
    fun nativeRoutesPreserveEncodedParametersAndAvoidDoubleProxying() {
        val primary = "https://radio.baipon.com/api/live?name=台北&type=hls"
        val backup = "https://example.org/live.m3u8?token=a+b&quality=high"
        val station = Station("Test", primary, fallback = backup)
        val automatic = streamRoutes(station, forceProxy = false)
        assertEquals(listOf(primary, backup), automatic.take(2))
        assertTrue(automatic.all(::isHlsStream))
        assertEquals(backup, Uri.parse(automatic.last()).getQueryParameter("url"))
        assertEquals(automatic.drop(2), streamRoutes(station, forceProxy = true))

        val presetProxy = "https://radio.baipon.com/api/proxy?station=hit&type=hls"
        assertEquals(listOf(presetProxy), streamRoutes(Station("Hit", presetProxy), forceProxy = false))
    }

    @Test
    fun hlsDetectionHandlesNestedProxiesAndMalformedTargets() {
        val source = "https://example.org/live.m3u8?token=a+b"
        val first = radioEndpoint("proxy", "url", source)
        assertTrue(isHlsStream(radioEndpoint("proxy", "url", first)))
        assertFalse(isHlsStream(radioEndpoint("proxy", "url", "http:not-a-hierarchical-url")))
        assertFalse(isHlsStream(radioEndpoint("proxy", "url", "https://example.org/live.mp3")))
    }

    @Test
    fun restoresOldProfileAndRemapsSavedAddressesWithoutDroppingAliases() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferenceName = "radio-test-" + UUID.randomUUID()
        val isolated = object : ContextWrapper(context) {
            override fun getSharedPreferences(name: String, mode: Int) =
                context.getSharedPreferences(preferenceName, mode)
        }
        try {
            val library = RadioLibrary(isolated)
            library.load()
            val before = library.stations
            assertTrue(before.size >= 500)
            assertTrue(before.groupBy(Station::url).any { (_, entries) -> entries.size > 1 })

            val old = before.first { it.legacy.isNotEmpty() }
            val deleted = before.first { it.url != old.url }
            val custom = Station("My station", "https://example.org/radio.mp3")
            library.migrate(JSONObject()
                .put("custom", JSONArray(listOf(custom.toJson())))
                .put("favorites", JSONArray(listOf(old.legacy, custom.url)))
                .put("deleted", JSONArray(listOf(deleted.url)))
                .put("order", JSONArray(listOf(custom.url, old.legacy)))
                .put("theme", "dark"))
            assertEquals(listOf(custom.url, old.url), library.stations.take(2).map(Station::url))
            assertEquals(setOf(old.url, custom.url), library.favorites)
            assertFalse(library.stations.any { it.url == deleted.url })
            library.migrate(JSONObject().put("theme", "light"))
            assertEquals("dark", RadioLibrary(isolated).theme)
            assertNotNull(library.stations.firstOrNull { it.name == "My station" })
        } finally {
            context.getSharedPreferences(preferenceName, Context.MODE_PRIVATE).edit().clear().commit()
            context.deleteSharedPreferences(preferenceName)
        }
    }
}
