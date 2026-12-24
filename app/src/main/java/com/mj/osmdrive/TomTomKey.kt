package com.mj.osmdrive

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * The user's own TomTom key (Settings > Live traffic). The app comes without one; without it nothing
 * from TomTom is shown or asked for. The key is kept on this phone and sent only to TomTom, and must
 * never end up in a log: use [get] for requests, its errors don't carry the address (the key is in it).
 */
object TomTomKey {
    /** Where the user gets a key. */
    const val SITE = "https://my.tomtom.com"

    enum class Answer { OK, BAD, LIMIT, FAILED }

    /** What is wrong with the saved key, as last seen while loading incidents ([Answer.BAD] or [Answer.LIMIT]). */
    @Volatile var problem: Answer? = null

    class HttpError(val code: Int, val answer: Answer) : Exception("TomTom answered $code")

    fun encode(key: String): String = URLEncoder.encode(key, "UTF-8")

    /** Text of a TomTom address. Background thread. */
    fun get(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000; conn.readTimeout = 15_000
            val code = conn.responseCode
            if (code != 200) {
                val body = conn.errorStream?.bufferedReader()?.use { it.readText().take(500) }.orEmpty()
                throw HttpError(code, meaning(code, body))
            }
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally { conn.disconnect() }
    }

    /** 401 = wrong key; 403 is that too unless it speaks of a limit; 429 = too many requests. */
    fun meaning(code: Int, body: String): Answer {
        val b = body.lowercase()
        val momentary = "qps" in b || "per second" in b
        return when {
            code == 401 -> Answer.BAD
            code == 429 -> if (momentary) Answer.FAILED else Answer.LIMIT
            code == 403 && momentary -> Answer.FAILED
            code == 403 -> if (listOf("limit", "quota", "allowance", "over rate", "exceed").any { it in b }) Answer.LIMIT else Answer.BAD
            else -> Answer.FAILED
        }
    }

    /** Tries [key] with one small incidents request. Background thread. */
    fun check(key: String): Answer = try {
        get("https://api.tomtom.com/traffic/services/5/incidentDetails?key=${encode(key)}&bbox=46.67,24.70,46.69,24.72" +
            "&fields=" + URLEncoder.encode("{incidents{properties{iconCategory}}}", "UTF-8") + "&language=en-GB&timeValidityFilter=present")
        Answer.OK
    } catch (e: HttpError) { e.answer } catch (e: Exception) { Answer.FAILED }
}
