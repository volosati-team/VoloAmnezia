package org.amnezia.vpn

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import org.amnezia.vpn.util.Log

object VoloRemote {
    private const val TAG = "VoloRemote"
    const val APP_BUILD = 2
    const val CONFIG_PATH = "volo-config/volo-config.json"
    const val SITES_PATH = "volo-config/volo-sites.json"
    private const val REPO = "volosati-team/VoloAmnezia"
    private const val BRANCH = "volo-oneclick"
    private const val MAX_TEXT_BYTES = 4 * 1024 * 1024
    private const val CONNECT_TIMEOUT_MS = 5000

    fun mirrorUrls(path: String): List<String> = listOf(
        "https://raw.githubusercontent.com/$REPO/$BRANCH/$path",
        "https://cdn.statically.io/gh/$REPO@$BRANCH/$path",
        "https://api.github.com/repos/$REPO/contents/$path?ref=$BRANCH",
        "https://cdn.jsdelivr.net/gh/$REPO@$BRANCH/$path",
        "https://fastly.jsdelivr.net/gh/$REPO@$BRANCH/$path"
    )

    fun fetchText(path: String, timeoutMs: Int = 8000): String? {
        val urls = mirrorUrls(path)
        val executor = Executors.newFixedThreadPool(urls.size) { runnable ->
            Thread(runnable).apply { isDaemon = true }
        }
        return try {
            val futures = urls.map { url -> executor.submit(Callable { httpGet(url, timeoutMs) }) }
            val deadline = System.currentTimeMillis() + timeoutMs + CONNECT_TIMEOUT_MS
            var result: String? = null
            while (result == null && System.currentTimeMillis() < deadline) {
                var waiting = false
                for (future in futures) {
                    if (!future.isDone) {
                        waiting = true
                        continue
                    }
                    val value = try {
                        future.get()
                    } catch (_: Exception) {
                        null
                    }
                    if (!value.isNullOrEmpty()) {
                        result = value
                        break
                    }
                }
                if (result != null || !waiting) {
                    break
                }
                Thread.sleep(100)
            }
            result
        } catch (e: Exception) {
            Log.w(TAG, "Fetch $path failed: ${e.message}")
            null
        } finally {
            executor.shutdownNow()
        }
    }

    fun downloadApk(url: String, destination: File, onProgress: (Int) -> Unit): Boolean {
        var connection: HttpURLConnection? = null
        return try {
            destination.delete()
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS * 3
                readTimeout = 30000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "VoloAmnezia")
            }
            connection = conn
            if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                Log.w(TAG, "APK $url: HTTP ${conn.responseCode}")
                return false
            }
            val total = conn.contentLengthLong
            var written = 0L
            var lastPercent = -1
            conn.inputStream.use { input ->
                FileOutputStream(destination).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) {
                            break
                        }
                        output.write(buffer, 0, read)
                        written += read
                        if (total > 0) {
                            val percent = (written * 100 / total).toInt()
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress(percent)
                            }
                        }
                    }
                }
            }
            total <= 0 || written == total
        } catch (e: Exception) {
            Log.w(TAG, "APK $url failed: ${e.message}")
            false
        } finally {
            connection?.disconnect()
        }
    }

    private fun httpGet(url: String, timeoutMs: Int): String? {
        var connection: HttpURLConnection? = null
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "VoloAmnezia")
                if (url.contains("api.github.com")) {
                    setRequestProperty("Accept", "application/vnd.github.v3.raw")
                }
            }
            connection = conn
            if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                return null
            }
            conn.inputStream.use { input ->
                val bytes = readLimited(input, MAX_TEXT_BYTES) ?: return null
                if (bytes.isEmpty()) null else String(bytes, Charsets.UTF_8)
            }
        } catch (e: Exception) {
            Log.w(TAG, "GET $url failed: ${e.message}")
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun readLimited(input: InputStream, limit: Int): ByteArray? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) {
                break
            }
            if (output.size() + read > limit) {
                return null
            }
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }
}
