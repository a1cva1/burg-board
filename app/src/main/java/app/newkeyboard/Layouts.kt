package app.newkeyboard

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * Layout packs: ONLY English is bundled by default. Every other language
 * layout — Bangla জাতীয়, even Avro — is a downloadable JSON pack hosted
 * on GitHub, downloaded on request and cached on-device. One layout per
 * language pack. Data only, never code; invalid downloads keep the old pack.
 */
object Layouts {

    data class Layout(
        val id: String,
        val name: String,
        val version: Int,
        val type: String, // "keys" or "avro"
        val rows: List<List<String>>,
        val shiftRows: List<List<String>> = emptyList()
    )

    val bundledEnglish = Layout(
        id = "en-qwerty",
        name = "English",
        version = 2,
        type = "keys",
        rows = listOf(
            "qwertyuiop".map { it.toString() },
            "asdfghjkl".map { it.toString() },
            "zxcvbnm".map { it.toString() }
        )
    )

    const val PREFS = "keyboard"
    const val KEY_LAYOUT_URL = "layout_url"
    const val KEY_ACTIVE_PACK = "active_pack"
    const val KEY_TENOR_KEY = "tenor_api_key"

    fun parse(json: String): Layout? {
        return try {
            val obj = JSONObject(json)
            fun readRows(key: String): List<List<String>>? {
                if (!obj.has(key)) return emptyList()
                val rowsJson = obj.getJSONArray(key)
                if (rowsJson.length() !in 1..5) return null
                val rows = mutableListOf<List<String>>()
                for (i in 0 until rowsJson.length()) {
                    val rowJson = rowsJson.getJSONArray(i)
                    if (rowJson.length() !in 1..12) return null
                    val row = mutableListOf<String>()
                    for (j in 0 until rowJson.length()) {
                        val label = rowJson.getString(j)
                        if (label.isEmpty() || label.length > 3) return null
                        row.add(label)
                    }
                    rows.add(row)
                }
                return rows
            }
            val rows = readRows("rows") ?: return null
            if (rows.isEmpty()) return null
            Layout(
                id = obj.optString("id", "remote"),
                name = obj.optString("name", "Remote"),
                version = obj.optInt("version", 1),
                type = obj.optString("type", "keys"),
                rows = rows,
                shiftRows = readRows("shiftRows") ?: emptyList()
            )
        } catch (e: Exception) {
            null
        }
    }

    private fun packFile(context: Context, id: String) =
        File(context.filesDir, "layout-$id.json")

    /** Downloaded packs on this device (English is always available). */
    fun installedPacks(context: Context): List<Layout> {
        val files = context.filesDir.listFiles { file ->
            file.name.startsWith("layout-") && file.name.endsWith(".json")
        } ?: return emptyList()
        return files.mapNotNull { file ->
            try {
                parse(file.readText())
            } catch (e: Exception) {
                null
            }
        }.sortedBy { it.name }
    }

    fun activePack(context: Context): Layout? {
        val id = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_ACTIVE_PACK, null) ?: return null
        return installedPacks(context).firstOrNull { it.id == id }
    }

    fun setActivePack(context: Context, id: String?) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_ACTIVE_PACK, id).apply()
    }

    /**
     * Download one layout pack over HTTPS and cache it if valid.
     * Blocking — call from a background thread. Returns a status message.
     */
    fun download(context: Context, url: String): String {
        if (!url.startsWith("https://")) return "URL must start with https://"
        return try {
            val connection = URL(url).openConnection() as HttpsURLConnection
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            val text = connection.inputStream.bufferedReader().use { it.readText() }
            val layout = parse(text) ?: return "Downloaded file is not a valid layout pack"
            packFile(context, layout.id).writeText(text)
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_LAYOUT_URL, url).apply()
            "Downloaded: ${layout.name} v${layout.version}. Globe key switches to it."
        } catch (e: Exception) {
            "Download failed (${e.message}). Keeping previous packs."
        }
    }
}
