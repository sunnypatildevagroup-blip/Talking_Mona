package com.sunny.talkingmona

import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Checks GitHub Releases for a newer build and downloads its APK. */
object Updater {
    const val REPO = "sunnypatildevagroup-blip/Talking_Mona"
    const val LINK = "https://github.com/$REPO/releases/latest"

    class Info(val build: Int, val url: String, val sizeBytes: Long)

    fun fetchLatest(): Info? {
        return try {
            val conn = URL("https://api.github.com/repos/$REPO/releases/latest").openConnection() as HttpURLConnection
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            if (conn.responseCode != 200) return null
            val json = JSONObject(conn.inputStream.bufferedReader().readText())
            val tag = json.getString("tag_name")
            val build = tag.filter { it.isDigit() }.toIntOrNull() ?: return null
            val assets = json.getJSONArray("assets")
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.getString("name").endsWith(".apk")) {
                    return Info(build, a.getString("browser_download_url"), a.optLong("size", 0L))
                }
            }
            null
        } catch (e: Exception) {
            null
        }
    }

    fun download(url: String, dest: File, onProgress: (Int) -> Unit): Boolean {
        return try {
            dest.parentFile?.mkdirs()
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.instanceFollowRedirects = true
            if (conn.responseCode !in 200..299) return false
            val total = conn.contentLengthLong
            conn.inputStream.use { input ->
                dest.outputStream().use { out ->
                    val buf = ByteArray(16384)
                    var got = 0L
                    var last = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        got += n
                        if (total > 0) {
                            val pct = (got * 100 / total).toInt()
                            if (pct != last) {
                                last = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
            }
            dest.length() > 100_000
        } catch (e: Exception) {
            false
        }
    }
}
