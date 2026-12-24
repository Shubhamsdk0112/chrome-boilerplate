/*
 *     Copyright (C) 2026 Gramophone yt-dlp importer contributors
 *
 *     This program is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     This program is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package org.akanework.gramophone.extras.importer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** YouTube was reached, but would not answer: 403 or 429 when it takes the phone for a robot, 5xx when it is ill itself. */
internal class YouTubeRefusal(code: Int) : IOException("YouTube answered $code")

/**
 * Where YouTube's own web pages get their contents from: no key, no account,
 * no cookies, and about a second per question, where starting yt-dlp for the
 * same takes several.
 *
 * [client] and [version] are the names the pages give themselves; the version
 * is just a date, and yesterday's is always accepted.
 */
internal class YouTubeApi(private val host: String, private val client: String, private val version: String) {

    /** Throws [IOException] when YouTube cannot be reached or refuses. A refusal is passed on, not argued with. */
    suspend fun ask(endpoint: String, body: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        body.put("context", JSONObject().put("client", client()))
        val connection = URI("https://$host/youtubei/v1/$endpoint?prettyPrint=false").toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("User-Agent", UA)
            connection.setRequestProperty("Origin", "https://$host")
            connection.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = connection.responseCode
            if (code != 200) throw YouTubeRefusal(code)
            JSONObject(connection.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8))
        } catch (e: JSONException) {
            throw IOException("YouTube sent something unreadable", e)
        } finally {
            connection.disconnect()
        }
    }

    /**
     * English on purpose: counts and dates are read from the page's text. No
     * country: YouTube then goes by where the phone really is, whatever its
     * language, and leaves out what would not play there.
     */
    private fun client(): JSONObject {
        val day = SimpleDateFormat("yyyyMMdd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(Date(System.currentTimeMillis() - 24 * 3600_000L))
        return JSONObject().put("clientName", client).put("clientVersion", "$version.$day.01.00").put("hl", "en")
    }

    private companion object {
        const val TIMEOUT_MS = 15_000
        const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:133.0) Gecko/20100101 Firefox/133.0"
    }
}

/** Visits every object under [node] with its key; a visitor returning true is done with it. */
internal fun walk(node: Any?, visit: (String, JSONObject) -> Boolean) {
    when (node) {
        is JSONObject -> node.keys().forEach { key ->
            val child = node.opt(key)
            if (child !is JSONObject || !visit(key, child)) walk(child, visit)
        }
        is JSONArray -> for (i in 0 until node.length()) walk(node.opt(i), visit)
    }
}

/** The first object under [root] with one of these [keys]. */
internal fun first(root: JSONObject, vararg keys: String): JSONObject? {
    var found: JSONObject? = null
    walk(root) { key, value ->
        if (found == null && key in keys) found = value
        found != null
    }
    return found
}

internal fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
