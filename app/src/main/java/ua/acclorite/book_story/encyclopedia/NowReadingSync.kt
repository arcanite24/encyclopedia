package ua.acclorite.book_story.encyclopedia

import android.content.Context
import android.content.Intent
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@EntryPoint
@InstallIn(SingletonComponent::class)
interface EncyclopediaEntryPoint {
    fun cloudRepository(): CloudRepository
}

/**
 * Publishes lightweight "Now Reading" state locally (for the Olauncher home screen widget)
 * and delegates reading progress/session/highlight sync to CloudRepository (with offline queueing).
 */
object NowReadingSync {
    const val ACTION_NOW_READING = "io.github.arcanite24.encyclopedia.NOW_READING"
    val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun repository(context: Context): CloudRepository =
        EntryPointAccessors.fromApplication(
            context.applicationContext,
            EncyclopediaEntryPoint::class.java
        ).cloudRepository()

    fun broadcast(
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
    }

    fun publish(
        context: Context,
        bookId: String,
        title: String,
        author: String,
        format: String,
        percent: Float,
        location: String? = null,
        page: Int = 0,
        totalPages: Int = 0
    ) {
        val clamped = percent.coerceIn(0f, 1f)
        broadcast(
            context = context,
            bookId = bookId,
            title = title,
            author = author,
            format = format,
            percent = clamped,
            page = page,
            totalPages = totalPages
        )

        if (bookId.isBlank()) return
        val repo = runCatching { repository(context) }.getOrNull() ?: return
        backgroundScope.launch {
            repo.pushReadingProgress(
                bookId = bookId,
                title = title,
                author = author,
                format = format,
                percent = clamped,
                location = location,
                page = page,
                totalPages = totalPages
            )
        }
    }

    fun recordSession(
        context: Context,
        bookId: String,
        startedAtMs: Long,
        endedAtMs: Long,
        pagesTurned: Int
    ) {
        if (bookId.isBlank()) return
        val repo = runCatching { repository(context) }.getOrNull() ?: return
        backgroundScope.launch {
            repo.pushReadingSession(
                bookId = bookId,
                startedAtMs = startedAtMs,
                endedAtMs = endedAtMs,
                pagesTurned = pagesTurned
            )
        }
    }

    fun saveHighlight(
        context: Context,
        bookId: String,
        text: String,
        note: String? = null,
        location: String? = null,
        chapter: String? = null,
        onComplete: ((Boolean) -> Unit)? = null
    ) {
        if (bookId.isBlank()) {
            onComplete?.invoke(false)
            return
        }
        val repo = runCatching { repository(context) }.getOrNull()
        if (repo == null) {
            onComplete?.invoke(false)
            return
        }
        backgroundScope.launch {
            val res = repo.pushHighlight(
                bookId = bookId,
                text = text,
                note = note,
                location = location,
                chapter = chapter
            )
            onComplete?.invoke(res.isSuccess)
        }
    }
}
