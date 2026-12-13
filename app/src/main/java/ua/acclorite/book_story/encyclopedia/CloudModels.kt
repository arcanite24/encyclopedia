package ua.acclorite.book_story.encyclopedia

import androidx.compose.runtime.Immutable

@Immutable
data class CloudFormat(
    val format: String,
    val size: Long,
    val version: String,
    val url: String
)

@Immutable
data class CloudBook(
    val id: String,
    val calibreId: Int,
    val title: String,
    val sortTitle: String,
    val authors: List<String>,
    val seriesName: String?,
    val seriesIndex: Double?,
    val tags: List<String>,
    val language: String?,
    val publisher: String?,
    val publishedAt: String?,
    val addedAt: String?,
    val updatedAt: String?,
    val description: String?,
    val coverUrl: String?,
    val formats: List<CloudFormat>
) {
    val authorLine: String
        get() = if (authors.isEmpty()) "Unknown author" else authors.joinToString(", ")

    val seriesLine: String?
        get() = seriesName?.let { name ->
            val idx = seriesIndex ?: 1.0
            val formatted = if (idx == idx.toLong().toDouble()) idx.toLong().toString() else idx.toString()
            "$name #$formatted"
        }

    fun preferredFormat(): CloudFormat? {
        val priority = listOf("epub", "kepub", "pdf", "fb2", "txt")
        for (fmt in priority) {
            formats.firstOrNull { it.format.equals(fmt, ignoreCase = true) }?.let { return it }
        }
        return null
    }
}

enum class CloudFilter(val label: String) {
    ALL("All"),
    DOWNLOADED("Downloaded"),
    CLOUD("Cloud")
}

enum class CloudSort(val label: String) {
    RECENT("Recent"),
    TITLE("Title"),
    AUTHOR("Author"),
    SERIES("Series")
}

data class CloudCatalogState(
    val books: List<CloudBook> = emptyList(),
    val downloadedIds: Set<String> = emptySet(),
    val downloadProgress: Map<String, Float> = emptyMap(),
    val lastSyncedAt: Long = 0L,
    val serverUrl: String = DEFAULT_SERVER_URL,
    val hasToken: Boolean = false,
    val isRefreshing: Boolean = false,
    val queueBanner: String? = null,
    val error: String? = null
) {
    companion object {
        const val DEFAULT_SERVER_URL = "https://multivac.club"
    }
}

@Immutable
data class RemoteReadingProgress(
    val bookId: String,
    val title: String,
    val author: String,
    val format: String,
    val percent: Float,
    val location: String?,
    val page: Int,
    val totalPages: Int,
    val device: String?,
    val updatedAt: String
)

@Immutable
data class QueuedBookItem(
    val id: String,
    val bookId: String,
    val title: String,
    val author: String,
    val createdAt: String?
)

@Immutable
data class ReadingHighlightItem(
    val id: String,
    val bookId: String,
    val text: String,
    val note: String?,
    val location: String?,
    val chapter: String?,
    val createdAt: String?
)

@Immutable
data class ExternalBookResult(
    val sourceId: String,
    val sourceItemId: String,
    val title: String,
    val authors: List<String>,
    val language: String?,
    val publicationYear: Int?,
    val formats: List<String>,
    val available: Boolean
) {
    val key: String get() = "$sourceId:$sourceItemId"
    val authorLine: String get() = if (authors.isEmpty()) "Unknown author" else authors.joinToString(", ")
}

@Immutable
data class ExternalAcquisitionJob(
    val id: String,
    val sourceId: String,
    val sourceItemId: String,
    val title: String,
    val authors: List<String>,
    val status: String,
    val error: String?
)

data class ExternalSearchState(
    val query: String = "",
    val results: List<ExternalBookResult> = emptyList(),
    val failures: List<String> = emptyList(),
    val jobs: List<ExternalAcquisitionJob> = emptyList(),
    val isSearching: Boolean = false,
    val isLoadingJobs: Boolean = false,
    val acquiringKeys: Set<String> = emptySet(),
    val acquiredKeys: Set<String> = emptySet(),
    val statusMessage: String? = null,
    val error: String? = null
)
