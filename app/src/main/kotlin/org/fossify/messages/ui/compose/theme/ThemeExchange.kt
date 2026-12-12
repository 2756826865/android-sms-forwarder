package org.fossify.messages.ui.compose.theme

import java.io.InputStream
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.fossify.messages.helpers.BackupPreferences
import org.json.JSONObject

/** Theme files never include device-local font files, wallpaper paths or other preferences. */
internal object ThemeExchange {
    private const val STORE = "gateway_appearance"
    private const val MAX_SIZE = 32 * 1024

    fun export(value: Appearance): String {
        val settings = mapOf(
            "mode" to value.mode, "dynamic" to value.dynamic, "accent" to value.accent,
            "amoled" to value.amoled, "blur" to value.blur, "key_color" to value.keyColor,
            "palette" to value.palette, "spec2025" to value.spec2025, "floating" to value.floating,
            "coui" to value.coui, "material" to value.material, "show_badge" to value.showBadge,
            "dashboard_layout" to value.dashboardLayout.name,
            "card_order" to value.cardOrder.joinToString(",") { it.name },
            "wallpaper_opacity" to value.wallpaperOpacity,
            "font" to if (value.font == "custom") "system" else value.font,
        )
        return JSONObject().put("version", 1).put(STORE, BackupPreferences.encode(settings)).toString(2)
    }

    fun read(input: InputStream): Appearance {
        val buffer = ByteArray(MAX_SIZE + 1)
        var size = 0
        while (size < buffer.size) {
            val count = input.read(buffer, size, buffer.size - size)
            if (count < 0) break
            size += count
        }
        require(size in 1..MAX_SIZE)
        val json = JSONObject(String(buffer, 0, size, Charsets.UTF_8))
        require(json.getInt("version") == 1 && json.length() == 2)
        val wrapped = JSONObject().put(STORE, json.getJSONObject(STORE))
        val values = BackupPreferences.parse(wrapped).getValue(STORE)
        require("key_color" in values && values["font"] != "custom")
        val theme = appearanceFromValues(values)
        require(theme.keyColor == 0 || theme.keyColor ushr 24 == 255)
        return theme
    }

    private val client by lazy {
        OkHttpClient.Builder().followRedirects(false).callTimeout(15, TimeUnit.SECONDS).build()
    }

    fun githubUrl(text: String): okhttp3.HttpUrl {
        val url = text.trim().toHttpUrl()
        require(url.isHttps && url.host == "raw.githubusercontent.com" && url.port == 443)
        require(url.username.isEmpty() && url.password.isEmpty() && url.encodedPath.endsWith(".json"))
        return url
    }

    fun download(text: String): Appearance {
        client.newCall(Request.Builder().url(githubUrl(text)).build()).execute().use { response ->
            check(response.isSuccessful)
            return read(requireNotNull(response.body).byteStream())
        }
    }
}
