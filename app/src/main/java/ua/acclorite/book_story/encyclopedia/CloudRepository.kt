package ua.acclorite.book_story.encyclopedia

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import ua.acclorite.book_story.data.storage.room.AppDatabase
import ua.acclorite.book_story.data.storage.room.entity.BookEntity
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

@Singleton
class CloudRepository @Inject constructor(
    private val application: Application,
    private val appDatabase: AppDatabase
) {
    private val prefs by lazy {
        application.getSharedPreferences("encyclopedia_cloud", Context.MODE_PRIVATE)
    }

    private val pdfProgressPrefs by lazy {
        application.getSharedPreferences("encyclopedia_pdf_progress", Context.MODE_PRIVATE)
    }

    private val cacheDir: File
        get() = File(application.filesDir, "cloud_cache").apply { mkdirs() }

    private val coversDir: File
        get() = File(application.filesDir, "cloud_covers").apply { mkdirs() }

    private val booksDir: File
        get() = File(application.filesDir, "cloud_books").apply { mkdirs() }

    private val catalogFile: File
        get() = File(cacheDir, "catalog.json")

    fun checkAutoProvisioning() {
        val extDir = application.getExternalFilesDir(null) ?: return
        val provFile = File(extDir, "multivac.json")
        if (!provFile.isFile) return
        runCatching {
            val json = JSONObject(provFile.readText())
            val url = json.optString("serverUrl", "").trim().trimEnd('/')
            val token = json.optString("token", "").trim()
            if (url.isNotEmpty() || token.isNotEmpty()) {
                prefs.edit().apply {
                    if (url.isNotEmpty()) putString(KEY_SERVER_URL, url)
                    if (token.isNotEmpty()) putString(KEY_TOKEN, token)
                }.apply()
                provFile.delete()
            }
        }
    }

    fun getServerUrl(): String =
        (prefs.getString(KEY_SERVER_URL, CloudCatalogState.DEFAULT_SERVER_URL)
            ?: CloudCatalogState.DEFAULT_SERVER_URL).trimEnd('/')

    fun getToken(): String = prefs.getString(KEY_TOKEN, "")?.trim().orEmpty()

    fun hasToken(): Boolean = getToken().isNotEmpty()

    fun getLastSyncedAt(): Long = prefs.getLong(KEY_LAST_SYNCED, 0L)

    fun saveConfig(serverUrl: String, token: String) {
        val cleanUrl = serverUrl.trim().trimEnd('/').ifEmpty { CloudCatalogState.DEFAULT_SERVER_URL }
        prefs.edit()
            .putString(KEY_SERVER_URL, cleanUrl)
            .putString(KEY_TOKEN, token.trim())
            .remove(KEY_ETAG)
            .apply()
    }

    fun loadCachedBooks(): List<CloudBook> {
        if (!catalogFile.isFile) return emptyList()
        return runCatching { parseCatalog(catalogFile.readText()) }.getOrDefault(emptyList())
    }

    fun getDownloadedBookIds(): Set<String> {
        val files = booksDir.listFiles() ?: return emptySet()
        return files
            .filter { it.isFile && !it.name.endsWith(".part") && it.length() > 0L }
            .map { it.nameWithoutExtension }
            .toSet()
    }

    fun getLocalFile(book: CloudBook): File? {
        val fmt = book.preferredFormat() ?: return null
        val direct = File(booksDir, "${book.id}.${fmt.format.lowercase()}")
        if (direct.isFile && direct.length() > 0L) return direct
        return booksDir.listFiles()?.firstOrNull {
            it.isFile && !it.name.endsWith(".part") && it.nameWithoutExtension == book.id && it.length() > 0L
        }
    }

    fun getStorageStats(): Pair<Int, Long> {
        val files = booksDir.listFiles()?.filter { it.isFile && !it.name.endsWith(".part") } ?: emptyList()
        return files.size to files.sumOf { it.length() }
    }

    suspend fun refreshCatalog(): Result<List<CloudBook>> = withContext(Dispatchers.IO) {
        runCatching {
            checkAutoProvisioning()
            val token = getToken()
            require(token.isNotEmpty()) { "Set your Multivac API token in Cloud Settings." }

            val url = URL("${getServerUrl()}/api/v1/books")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 20_000
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Accept", "application/json")
                prefs.getString(KEY_ETAG, null)?.let { etag ->
                    if (catalogFile.isFile) {
                        setRequestProperty("If-None-Match", etag)
                    }
                }
            }

            try {
                val code = conn.responseCode
                when (code) {
                    304 -> {
                        prefs.edit().putLong(KEY_LAST_SYNCED, System.currentTimeMillis()).apply()
                        loadCachedBooks()
                    }
                    200 -> {
                        val body = conn.inputStream.bufferedReader().use { it.readText() }
                        val books = parseCatalog(body)
                        catalogFile.writeText(body)
                        prefs.edit()
                            .putString(KEY_ETAG, conn.getHeaderField("ETag"))
                            .putLong(KEY_LAST_SYNCED, System.currentTimeMillis())
                            .apply()
                        books
                    }
                    401, 403 -> error("Authentication failed ($code). Check your Multivac token.")
                    else -> error("Server returned HTTP $code")
                }
            } finally {
                conn.disconnect()
            }
        }
    }

    suspend fun getOrFetchEinkCover(book: CloudBook): File? = withContext(Dispatchers.IO) {
        val coverUrl = book.coverUrl ?: return@withContext null
        val versionHash = (book.updatedAt ?: "0").hashCode().toUInt().toString(16)
        val outFile = File(coversDir, "${book.id}_$versionHash.png")
        if (outFile.isFile && outFile.length() > 0L) return@withContext outFile

        val token = getToken()
        if (token.isEmpty()) return@withContext null

        runCatching {
            val fullUrl = if (coverUrl.startsWith("http")) coverUrl else "${getServerUrl()}$coverUrl"
            val conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 15_000
                setRequestProperty("Authorization", "Bearer $token")
            }
            try {
                if (conn.responseCode != 200) return@runCatching null
                val rawBytes = conn.inputStream.use { it.readBytes() }
                val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
                    ?: return@runCatching null
                val dithered = scaleAndDitherForEink(decoded, 240, 360)
                decoded.recycle()
                FileOutputStream(outFile).use { fos ->
                    dithered.compress(Bitmap.CompressFormat.PNG, 100, fos)
                }
                dithered.recycle()
                outFile
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    suspend fun downloadBook(
        book: CloudBook,
        onProgress: (Float) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val fmt = book.preferredFormat() ?: error("No supported format (EPUB or PDF) for ${book.title}")
            val token = getToken()
            require(token.isNotEmpty()) { "Missing Multivac API token" }

            val ext = fmt.format.lowercase()
            val finalFile = File(booksDir, "${book.id}.$ext")
            val partFile = File(booksDir, "${book.id}.$ext.part")

            var existingBytes = if (partFile.isFile) partFile.length() else 0L
            val fullUrl = if (fmt.url.startsWith("http")) fmt.url else "${getServerUrl()}${fmt.url}"

            val conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12_000
                readTimeout = 30_000
                setRequestProperty("Authorization", "Bearer $token")
                if (existingBytes > 0L) {
                    setRequestProperty("Range", "bytes=$existingBytes-")
                }
            }

            try {
                val code = conn.responseCode
                if (code == 416) {
                    partFile.delete()
                    existingBytes = 0L
                    error("Partial file out of range; tap again to retry.")
                }
                if (code != 200 && code != 206) {
                    error("Download failed (HTTP $code)")
                }

                val append = code == 206 && existingBytes > 0L
                val contentLength = conn.contentLengthLong
                val totalBytes = if (append && contentLength > 0L) {
                    existingBytes + contentLength
                } else if (contentLength > 0L) {
                    contentLength
                } else {
                    fmt.size
                }

                if (!append) {
                    existingBytes = 0L
                }

                RandomAccessFile(partFile, "rw").use { raf ->
                    if (append) raf.seek(existingBytes) else raf.setLength(0L)
                    conn.inputStream.use { input ->
                        val buffer = ByteArray(32 * 1024)
                        var downloaded = existingBytes
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            raf.write(buffer, 0, read)
                            downloaded += read
                            if (totalBytes > 0L) {
                                onProgress((downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f))
                            }
                        }
                    }
                }

                if (finalFile.exists()) finalFile.delete()
                check(partFile.renameTo(finalFile)) { "Failed to finalize downloaded file" }
                onProgress(1f)
                finalFile
            } finally {
                conn.disconnect()
            }
        }
    }

    suspend fun ensureLocalRoomBook(book: CloudBook, localFile: File): Int = withContext(Dispatchers.IO) {
        val coverFile = getOrFetchEinkCover(book)
        val coverUri = coverFile?.let { Uri.fromFile(it).toString() }
        val existing = appDatabase.bookDao.findBooksByUuid(book.id).firstOrNull()
        if (existing != null) {
            val updated = existing.copy(
                title = book.title,
                author = book.authorLine,
                description = book.description,
                filePath = localFile.absolutePath,
                image = coverUri ?: existing.image
            )
            appDatabase.bookDao.updateBook(updated)
            return@withContext existing.id
        }

        val entity = BookEntity(
            uuid = book.id,
            title = book.title,
            author = book.authorLine,
            description = book.description,
            filePath = localFile.absolutePath,
            currentNodeId = 0,
            currentNodeIntraOffset = 0,
            totalNodes = 0,
            currentOffset = 0,
            totalLength = 0,
            image = coverUri,
            categories = emptyList(),
            scrollIndex = 0,
            scrollOffset = 0,
            progress = 0f
        )
        appDatabase.bookDao.insertBook(entity)
        appDatabase.bookDao.findBooksByUuid(book.id).first().id
    }

    suspend fun removeDownload(book: CloudBook) = withContext(Dispatchers.IO) {
        booksDir.listFiles()?.forEach { file ->
            if (file.nameWithoutExtension == book.id || file.name.startsWith("${book.id}.")) {
                file.delete()
            }
        }
        // Keep BookEntity row and reading progress intact; just clear filePath
        appDatabase.bookDao.findBooksByUuid(book.id).firstOrNull()?.let { existing ->
            appDatabase.bookDao.updateBook(existing.copy(filePath = ""))
        }
    }

    suspend fun importLocalUri(uri: Uri): Result<Pair<String, File?>> = withContext(Dispatchers.IO) {
        runCatching {
            val cr = application.contentResolver
            var displayName = "imported_book.epub"
            cr.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) displayName = c.getString(idx) ?: displayName
                }
            }
            val ext = displayName.substringAfterLast('.', "").lowercase()
            val allowed = setOf("epub", "pdf", "azw3", "mobi", "fb2", "txt", "cbz", "cbr")
            require(ext in allowed) { "Unsupported book format: .$ext" }

            val bytes = cr.openInputStream(uri)?.use { it.readBytes() }
                ?: error("Could not read selected file")
            require(bytes.isNotEmpty()) { "Selected file is empty" }

            // 1. Upload to Multivac ingest if token is configured
            val token = getToken()
            if (token.isNotEmpty()) {
                val boundary = "----EncyclopediaBoundary${System.currentTimeMillis()}"
                val url = URL("${getServerUrl()}/api/v1/books/import")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 15_000
                    readTimeout = 60_000
                    doOutput = true
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                }
                try {
                    conn.outputStream.use { out ->
                        val header = buildString {
                            append("--$boundary\r\n")
                            append("Content-Disposition: form-data; name=\"file\"; filename=\"$displayName\"\r\n")
                            append("Content-Type: application/octet-stream\r\n\r\n")
                        }
                        out.write(header.toByteArray(Charsets.UTF_8))
                        out.write(bytes)
                        out.write("\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8))
                    }
                    val code = conn.responseCode
                    if (code !in 200..299) {
                        val errBody = conn.errorStream?.bufferedReader()?.readText().orEmpty()
                        error("Upload to Multivac failed (HTTP $code): $errBody")
                    }
                } finally {
                    conn.disconnect()
                }
            }

            // 2. Also keep a local copy if directly readable (EPUB / PDF) so you can open immediately
            val localFile = if (ext == "epub" || ext == "pdf") {
                val safeId = "local-${System.currentTimeMillis()}"
                File(booksDir, "$safeId.$ext").apply { writeBytes(bytes) }
            } else null

            displayName to localFile
        }
    }

    fun getPdfProgress(key: String): Pair<Int, Int> {
        val page = pdfProgressPrefs.getInt("page_$key", 0)
        val total = pdfProgressPrefs.getInt("total_$key", 0)
        return page to total
    }

    fun savePdfProgress(key: String, page: Int, total: Int) {
        pdfProgressPrefs.edit()
            .putInt("page_$key", page)
            .putInt("total_$key", total)
            .apply()
    }

    suspend fun searchExternalSources(query: String): Result<Pair<List<ExternalBookResult>, List<String>>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val token = getToken()
                require(token.isNotEmpty()) { "Missing Multivac API token" }
                val clean = query.trim()
                require(clean.isNotEmpty()) { "Enter a title or author to search" }

                val url = URL("${getServerUrl()}/api/v1/books/external/search")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 15_000
                    readTimeout = 45_000
                    doOutput = true
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Accept", "application/json")
                }
                try {
                    val payload = JSONObject().apply {
                        put("query", clean)
                        put("page", 1)
                        put("page_size", 20)
                    }.toString()
                    conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }

                    val code = conn.responseCode
                    val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                        ?.bufferedReader()?.use { it.readText() }.orEmpty()
                    if (code !in 200..299) {
                        val errMsg = runCatching { JSONObject(body).optString("error") }.getOrNull()
                            ?.takeIf { it.isNotBlank() } ?: "Search failed (HTTP $code)"
                        error(errMsg)
                    }

                    val root = JSONObject(body)
                    val results = ArrayList<ExternalBookResult>()
                    val sourcesArr = root.optJSONArray("sources") ?: JSONArray()
                    for (i in 0 until sourcesArr.length()) {
                        val srcObj = sourcesArr.getJSONObject(i)
                        val srcId = srcObj.optString("source_id", "")
                        val itemsArr = srcObj.optJSONArray("results") ?: JSONArray()
                        for (j in 0 until itemsArr.length()) {
                            val item = itemsArr.getJSONObject(j)
                            val authorsArr = item.optJSONArray("authors") ?: JSONArray()
                            val authors = List(authorsArr.length()) { idx -> authorsArr.optString(idx) }
                                .filter { it.isNotBlank() }
                            val formatsArr = item.optJSONArray("formats") ?: JSONArray()
                            val formats = List(formatsArr.length()) { idx -> formatsArr.optString(idx) }
                                .filter { it.isNotBlank() }
                            val year = if (!item.isNull("publication_year")) {
                                item.optInt("publication_year", 0).takeIf { it > 0 }
                            } else null
                            results.add(
                                ExternalBookResult(
                                    sourceId = item.optString("source_id", srcId),
                                    sourceItemId = item.optString("source_item_id", ""),
                                    title = item.optString("title", "Untitled"),
                                    authors = authors,
                                    language = item.optString("language").takeIf { it.isNotBlank() && it != "null" },
                                    publicationYear = year,
                                    formats = formats,
                                    available = item.optBoolean("available", true)
                                )
                            )
                        }
                    }

                    val failures = ArrayList<String>()
                    val failArr = root.optJSONArray("failures") ?: JSONArray()
                    for (i in 0 until failArr.length()) {
                        val f = failArr.getJSONObject(i)
                        val sid = f.optString("source_id", "source")
                        val msg = f.optString("message", "unavailable")
                        failures.add("$sid: $msg")
                    }

                    results to failures
                } finally {
                    conn.disconnect()
                }
            }
        }

    suspend fun acquireExternalBook(sourceId: String, sourceItemId: String): Result<ExternalAcquisitionJob> =
        withContext(Dispatchers.IO) {
            runCatching {
                val token = getToken()
                require(token.isNotEmpty()) { "Missing Multivac API token" }

                val url = URL("${getServerUrl()}/api/v1/books/external/acquire")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    doOutput = true
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Accept", "application/json")
                }
                try {
                    val payload = JSONObject().apply {
                        put("source_id", sourceId)
                        put("source_item_id", sourceItemId)
                    }.toString()
                    conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }

                    val code = conn.responseCode
                    val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                        ?.bufferedReader()?.use { it.readText() }.orEmpty()
                    if (code !in 200..299) {
                        val errMsg = runCatching { JSONObject(body).optString("error") }.getOrNull()
                            ?.takeIf { it.isNotBlank() } ?: "Acquire failed (HTTP $code)"
                        error(errMsg)
                    }

                    val root = JSONObject(body)
                    val jobObj = root.optJSONObject("job") ?: root
                    parseExternalJob(jobObj)
                } finally {
                    conn.disconnect()
                }
            }
        }

    suspend fun listExternalJobs(): Result<List<ExternalAcquisitionJob>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val token = getToken()
                require(token.isNotEmpty()) { "Missing Multivac API token" }

                val url = URL("${getServerUrl()}/api/v1/books/external/jobs")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 10_000
                    readTimeout = 20_000
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("Accept", "application/json")
                }
                try {
                    val code = conn.responseCode
                    val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                        ?.bufferedReader()?.use { it.readText() }.orEmpty()
                    if (code !in 200..299) {
                        error("Failed to load jobs (HTTP $code)")
                    }
                    val root = JSONObject(body)
                    val arr = root.optJSONArray("jobs") ?: JSONArray()
                    List(arr.length()) { idx -> parseExternalJob(arr.getJSONObject(idx)) }
                } finally {
                    conn.disconnect()
                }
            }
        }

    private fun parseExternalJob(obj: JSONObject): ExternalAcquisitionJob {
        val authorsArr = obj.optJSONArray("authors") ?: JSONArray()
        val authors = List(authorsArr.length()) { idx -> authorsArr.optString(idx) }.filter { it.isNotBlank() }
        val err = obj.optString("error_message").takeIf { it.isNotBlank() && it != "null" }
            ?: obj.optString("error").takeIf { it.isNotBlank() && it != "null" }
        return ExternalAcquisitionJob(
            id = obj.optString("id", ""),
            sourceId = obj.optString("source_id", ""),
            sourceItemId = obj.optString("source_item_id", ""),
            title = obj.optString("title", "Book"),
            authors = authors,
            status = obj.optString("status", "queued"),
            error = err
        )
    }

    private fun parseCatalog(jsonStr: String): List<CloudBook> {
        val root = JSONObject(jsonStr)
        val arr = root.optJSONArray("books") ?: JSONArray()
        val list = ArrayList<CloudBook>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val authorsArr = obj.optJSONArray("authors") ?: JSONArray()
            val authors = List(authorsArr.length()) { idx -> authorsArr.getString(idx) }

            val tagsArr = obj.optJSONArray("tags") ?: JSONArray()
            val tags = List(tagsArr.length()) { idx -> tagsArr.getString(idx) }

            val seriesObj = obj.optJSONObject("series")
            val seriesName = seriesObj?.optString("name")?.takeIf { it.isNotBlank() }
            val seriesIndex = if (seriesObj != null && !seriesObj.isNull("index")) {
                seriesObj.optDouble("index", 1.0)
            } else null

            val coverObj = obj.optJSONObject("cover")
            val coverUrl = coverObj?.optString("url")?.takeIf { it.isNotBlank() }

            val formatsArr = obj.optJSONArray("formats") ?: JSONArray()
            val formats = List(formatsArr.length()) { idx ->
                val f = formatsArr.getJSONObject(idx)
                CloudFormat(
                    format = f.getString("format"),
                    size = f.optLong("size", 0L),
                    version = f.optString("version", ""),
                    url = f.getString("url")
                )
            }

            list.add(
                CloudBook(
                    id = obj.getString("id"),
                    calibreId = obj.optInt("calibreId", 0),
                    title = obj.getString("title"),
                    sortTitle = obj.optString("sortTitle", obj.getString("title")),
                    authors = authors,
                    seriesName = seriesName,
                    seriesIndex = seriesIndex,
                    tags = tags,
                    language = obj.optString("language").takeIf { it.isNotBlank() && it != "null" },
                    publisher = obj.optString("publisher").takeIf { it.isNotBlank() && it != "null" },
                    publishedAt = obj.optString("publishedAt").takeIf { it.isNotBlank() && it != "null" },
                    addedAt = obj.optString("addedAt").takeIf { it.isNotBlank() && it != "null" },
                    updatedAt = obj.optString("updatedAt").takeIf { it.isNotBlank() && it != "null" },
                    description = obj.optString("description").takeIf { it.isNotBlank() && it != "null" },
                    coverUrl = coverUrl,
                    formats = formats
                )
            )
        }
        return list
    }

    private fun scaleAndDitherForEink(src: Bitmap, maxW: Int, maxH: Int): Bitmap {
        val ratio = minOf(maxW.toFloat() / src.width.coerceAtLeast(1), maxH.toFloat() / src.height.coerceAtLeast(1))
        val targetW = (src.width * ratio).roundToInt().coerceAtLeast(1)
        val targetH = (src.height * ratio).roundToInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(src, targetW, targetH, true)

        val pixels = IntArray(targetW * targetH)
        scaled.getPixels(pixels, 0, targetW, 0, 0, targetW, targetH)
        if (scaled !== src) scaled.recycle()

        val gray = FloatArray(pixels.size)
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            gray[i] = 0.299f * r + 0.587f * g + 0.114f * b
        }

        // 16-level Floyd-Steinberg dithering for e-ink displays
        for (y in 0 until targetH) {
            for (x in 0 until targetW) {
                val idx = y * targetW + x
                val oldVal = gray[idx].coerceIn(0f, 255f)
                val newVal = (oldVal / 17f).roundToInt().coerceIn(0, 15) * 17
                val err = oldVal - newVal
                pixels[idx] = (0xFF shl 24) or (newVal shl 16) or (newVal shl 8) or newVal
                if (x + 1 < targetW) gray[idx + 1] += err * (7f / 16f)
                if (y + 1 < targetH) {
                    if (x > 0) gray[idx + targetW - 1] += err * (3f / 16f)
                    gray[idx + targetW] += err * (5f / 16f)
                    if (x + 1 < targetW) gray[idx + targetW + 1] += err * (1f / 16f)
                }
            }
        }

        return Bitmap.createBitmap(pixels, targetW, targetH, Bitmap.Config.ARGB_8888)
    }

    companion object {
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_TOKEN = "token"
        private const val KEY_ETAG = "etag"
        private const val KEY_LAST_SYNCED = "last_synced"
    }
}
