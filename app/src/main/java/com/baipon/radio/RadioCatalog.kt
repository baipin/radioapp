
package com.baipon.radio

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

internal const val RADIO_HOME = "https://radio.baipon.com/"

internal data class Station(
    val name: String, val url: String, val category: String = "", val logo: String = "",
    val fallback: String = "", val legacy: String = "", val programme: String = "",
    val nowPlaying: String = ""
) {
    val id: String get() = "$url\n$name\n$category"

    fun toJson() = JSONObject().put("name", name).put("url", url).put("category", category)
        .put("logo", logo).put("fallbackUrl", fallback).put("legacyUrl", legacy)
        .put("programme", programme).put("nowPlaying", nowPlaying)

    companion object {
        fun fromJson(json: JSONObject): Station? {
            val name = json.optString("name").trim()
            val url = json.optString("url").trim()
            if (name.isBlank() || !isRadioUrl(url)) return null
            return Station(name, url, json.optString("category"), json.optString("logo"),
                json.optString("fallbackUrl"), json.optString("legacyUrl"),
                json.optString("programme"), json.optString("nowPlaying"))
        }
    }
}

internal fun isRadioUrl(value: String): Boolean {
    val uri = Uri.parse(value)
    return (uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) &&
        !uri.host.isNullOrEmpty() && uri.userInfo == null
}

internal fun radioEndpoint(path: String, key: String, value: String): String =
    Uri.parse(RADIO_HOME).buildUpon().appendEncodedPath("api/$path")
        .appendQueryParameter(key, value).build().toString()

internal suspend fun readRadioText(address: String, readTimeout: Int = 8_000): String =
    withContext(Dispatchers.IO) {
        val connection = URL(address).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 5_000
            connection.readTimeout = readTimeout
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

internal object WebCatalog {
    private val array = Regex("""\b(?:var|const|let)\s+radioStations\s*=\s*\[([\s\S]*?)\]\s*;""")
    private val entry = Regex("""\{((?:"(?:\\.|[^"\\])*"|[^"{}])*)\}""")
    private val field = Regex("""(?:^|,)\s*(\w+)\s*:\s*("(?:\\.|[^"\\])*")""")
    private val backgroundRule = Regex("""\bbody\s*::?before\s*\{([^}]*)\}""", RegexOption.IGNORE_CASE)
    private val backgroundImage = Regex("""background(?:-image)?\s*:[^;{}]*?url\(\s*['"]?([^'")]+)""",
        RegexOption.IGNORE_CASE)
    private val catalogScript = Regex("""<script\b[^>]*\bsrc\s*=\s*['"]([^'"]*js/radio\.js(?:\?[^'"]*)?)['"]""",
        RegexOption.IGNORE_CASE)
    private val linkTag = Regex("""<link\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val stylesheet = Regex("""\brel\s*=\s*['"]stylesheet['"]""", RegexOption.IGNORE_CASE)
    private val href = Regex("""\bhref\s*=\s*['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE)

    fun parse(script: String): List<Station> {
        val entries = array.find(script)?.groupValues?.get(1).orEmpty()
        return entry.findAll(entries).mapNotNull { station ->
            val fields = field.findAll(station.groupValues[1]).joinToString(",") {
                "\"${it.groupValues[1]}\":${it.groupValues[2]}"
            }
            runCatching { Station.fromJson(JSONObject("{$fields}")) }.getOrNull()
        }.toList()
    }

    fun directory(html: String): String =
        siteUrl(RADIO_HOME, catalogScript.find(html)?.groupValues?.get(1)) ?: "${RADIO_HOME}js/radio.js"

    fun background(css: String, base: String = RADIO_HOME): String? =
        backgroundRule.findAll(css).mapNotNull { rule ->
            backgroundImage.findAll(rule.groupValues[1]).lastOrNull()?.groupValues?.get(1)
                ?.let { siteUrl(base, it.trim()) }
        }.lastOrNull()

    fun stylesheets(html: String): List<String> = linkTag.findAll(html)
        .filter { stylesheet.containsMatchIn(it.value) }
        .mapNotNull { siteUrl(RADIO_HOME, href.find(it.value)?.groupValues?.get(1)) }.toList()

    private fun siteUrl(base: String, path: String?): String? = path?.let {
        runCatching { URL(URL(base), it.replace("&amp;", "&")) }.getOrNull()
            ?.takeIf { url -> url.protocol == "https" && url.host == "radio.baipon.com" }?.toString()
    }
}

internal fun stationArray(array: JSONArray): List<Station> =
    (0 until array.length()).mapNotNull { index -> array.optJSONObject(index)?.let(Station::fromJson) }

internal class RadioLibrary(context: Context) {
    private val preferences = context.getSharedPreferences("native_radio", Context.MODE_PRIVATE)
    private val app = context.applicationContext
    private val catalogFile = File(app.cacheDir, "radio-catalog.js")
    private var official by mutableStateOf(emptyList<Station>())
    private var profile by mutableStateOf(
        runCatching { JSONObject(preferences.getString("profile", "{}")!!) }.getOrDefault(JSONObject())
    )

    var refreshing by mutableStateOf(false)
        private set
    var synchronizationFailed by mutableStateOf(false)
        private set
    var background by mutableStateOf(preferences.getString("background", null))
        private set

    val migrated: Boolean get() = profile.optBoolean("migrated")
    val theme: String get() = profile.optString("theme")
    val favorites: Set<String> get() = strings(profile.optJSONArray("favorites")).toSet()

    val stations: List<Station> get() {
        val overrides = custom().associateBy(Station::url)
        val presetUrls = official.mapTo(hashSetOf(), Station::url)
        val entries = official.map { preset ->
            overrides[preset.url]?.copy(
                fallback = preset.fallback, legacy = preset.legacy,
                programme = preset.programme, nowPlaying = preset.nowPlaying
            ) ?: preset
        } + overrides.values.filterNot { it.url in presetUrls }
        val deleted = strings(profile.optJSONArray("deleted")).toHashSet()
        val ranks = strings(profile.optJSONArray("order")).withIndex().associate { it.value to it.index }
        return entries.distinctBy(Station::id).filterNot { it.url in deleted }.sortedBy { ranks[it.url] ?: Int.MAX_VALUE }
    }

    fun officialStation(url: String): Station? = official.firstOrNull { it.url == url }

    suspend fun load() {
        val local = withContext(Dispatchers.IO) {
            val cached = runCatching { WebCatalog.parse(catalogFile.readText()) }.getOrDefault(emptyList())
            cached.ifEmpty { app.assets.open("radio.js").bufferedReader().use { WebCatalog.parse(it.readText()) } }
        }
        if (official.isEmpty()) official = local
    }

    suspend fun refresh(): Boolean {
        if (refreshing) return false
        refreshing = true
        synchronizationFailed = false
        try {
            val html = ioOrNull { readRadioText(RADIO_HOME) }.orEmpty()
            val script = ioOrNull { readRadioText(WebCatalog.directory(html)) }
            val updated = script?.let(WebCatalog::parse).orEmpty()
            if (updated.isEmpty()) {
                synchronizationFailed = true
            } else {
                official = updated
                withContext(Dispatchers.IO) { runCatching { catalogFile.writeText(requireNotNull(script)) } }
            }
            val image = WebCatalog.background(html) ?: WebCatalog.stylesheets(html).asReversed().firstNotNullOfOrNull {
                val css = ioOrNull { readRadioText(it) }.orEmpty()
                WebCatalog.background(css, it)
            }
            if (image != null) {
                background = image
                preferences.edit().putString("background", image).apply()
            }
            return updated.isNotEmpty()
        } finally {
            refreshing = false
        }
    }

    fun migrate(payload: JSONObject) {
        if (migrated) return
        fun currentUrl(url: String): String = official.firstOrNull {
            it.legacy == url || it.fallback == url
        }?.url ?: url.replaceFirst("https://radioback.baipon.com/api/live?", "${RADIO_HOME}api/live?")
        val previous = stationArray(payload.optJSONArray("custom") ?: JSONArray())
            .map { it.copy(url = currentUrl(it.url)) }
        update {
            put("custom", stationJson((previous + custom()).associateBy(Station::url).values))
            for (key in listOf("favorites", "deleted", "order")) {
                val old = strings(payload.optJSONArray(key)).map(::currentUrl)
                put(key, JSONArray((strings(optJSONArray(key)) + old).distinct()))
            }
            if (theme.isEmpty()) put("theme", payload.optString("theme"))
            put("migrated", true)
        }
    }

    fun setTheme(dark: Boolean) = update { put("theme", if (dark) "dark" else "light") }

    fun toggleFavorite(url: String) = update {
        val values = favorites.toMutableSet()
        if (!values.remove(url)) values.add(url)
        put("favorites", JSONArray(values.toList()))
    }

    fun save(station: Station, previousUrl: String?) = update {
        val deleted = strings(optJSONArray("deleted")).toMutableSet()
        deleted.remove(station.url)
        if (previousUrl != null && previousUrl != station.url) {
            deleted.add(previousUrl)
            for (key in listOf("favorites", "order")) {
                put(key, JSONArray(strings(optJSONArray(key)).map { if (it == previousUrl) station.url else it }.distinct()))
            }
        }
        put("deleted", JSONArray(deleted.toList()))
        put("custom", stationJson(custom().filterNot { it.url == station.url || it.url == previousUrl } + station))
    }

    fun delete(url: String) = update {
        put("custom", stationJson(custom().filterNot { it.url == url }))
        put("deleted", JSONArray((strings(optJSONArray("deleted")) + url).distinct()))
    }

    fun importStations(stations: List<Station>) = update {
        val imported = stations.mapTo(hashSetOf(), Station::url)
        put("custom", stationJson((custom() + stations).associateBy(Station::url).values))
        put("deleted", JSONArray(strings(optJSONArray("deleted")).filterNot { it in imported }))
    }

    fun move(url: String, adjacent: String) = update {
        val order = stations.map(Station::url).distinct().toMutableList()
        val from = order.indexOf(url)
        val to = order.indexOf(adjacent)
        if (from >= 0 && to >= 0) {
            order[from] = adjacent
            order[to] = url
            put("order", JSONArray(order))
        }
    }

    private fun custom() = stationArray(profile.optJSONArray("custom") ?: JSONArray())

    private fun update(action: JSONObject.() -> Unit) {
        val next = JSONObject(profile.toString()).apply(action)
        preferences.edit().putString("profile", next.toString()).apply()
        profile = next
    }
}

private fun strings(array: JSONArray?): List<String> =
    if (array == null) emptyList() else (0 until array.length()).mapNotNull { array.opt(it) as? String }

private fun stationJson(stations: Collection<Station>) = JSONArray(stations.map(Station::toJson))

internal suspend fun <T> ioOrNull(action: suspend () -> T): T? =
    try { action() } catch (_: java.io.IOException) { null }
