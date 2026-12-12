package ua.acclorite.book_story.encyclopedia

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant

/**
 * Publishes lightweight "Now Reading" state locally (for the Olauncher home screen widget)
 * and syncs reading progress to Prime Radiant (/api/v1/reading/progress/:bookId) when online.
 */
object NowReadingSync {
    const val ACTION_NOW_READING = "io.github.arcanite24.encyclopedia.NOW_READING"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun publish(
        context: Context,
        bookId: String,
        title: String,
        author: String,
        format: String,
        percent: Float,
        page: Int = 0,
        totalPages: Int = 0
    ) {
        val clamped = percent.coerceIn(0f, 1f)
        val appCtx = context.applicationContext

        // 1. Broadcast locally for the Olauncher fork (works offline)
        val intent = Intent(ACTION_NOW_READING).apply {
            putExtra("bookId", bookId)
            putExtra("title", title)
            putExtra("author", author)
            putExtra("format", format)
            putExtra("percent", clamped)
            putExtra("page", page)
            putExtra("totalPages", totalPages)
            putExtra("updatedAt", System.currentTimeMillis())
        }
        runCatching { appCtx.sendBroadcast(intent) }

        // 2. Sync to Prime Radiant in the background (best-effort, fails silently when offline)
        scope.launch {
            runCatching {
                val prefs = appCtx.getSharedPreferences("encyclopedia_cloud", Context.MODE_PRIVATE)
                val serverUrl = (prefs.getString("server_url", CloudCatalogState.DEFAULT_SERVER_URL)
                    ?: CloudCatalogState.DEFAULT_SERVER_URL).trimEnd('/')
                val token = prefs.getString("token", "")?.trim().orEmpty()
                if (token.isEmpty() || bookId.isBlank()) return@runCatching

                val payload = JSONObject().apply {
                    put("title", title)
                    put("author", author)
                    put("format", format)
                    put("percent", clamped.toDouble())
                    put("page", page)
                    put("totalPages", totalPages)
                    put("device", "bigme-b7-pro")
                    put("updatedAt", Instant.now().toString())
                }.toString()

                val conn = (URL("$serverUrl/api/v1/reading/progress/$bookId").openConnection() as HttpURLConnection).apply {
                    requestMethod = "PUT"
                    connectTimeout = 5_000
                    readTimeout = 8_000
                    doOutput = true
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("Content-Type", "application/json")
                }
                try {
                    conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                    conn.responseCode
                } finally {
                    conn.disconnect()
                }
            }
        }
    }
}
