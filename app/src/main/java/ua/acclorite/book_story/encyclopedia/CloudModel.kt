package ua.acclorite.book_story.encyclopedia

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

sealed interface OpenBookTarget {
    data class Epub(val roomBookId: Int) : OpenBookTarget
    data class Pdf(val filePath: String, val title: String, val progressKey: String) : OpenBookTarget
}

@HiltViewModel
class CloudModel @Inject constructor(
    private val repository: CloudRepository
) : ViewModel() {

    private val _state = MutableStateFlow(CloudCatalogState())
    val state = _state.asStateFlow()

    private val _coverFiles = MutableStateFlow<Map<String, File>>(emptyMap())
    val coverFiles = _coverFiles.asStateFlow()

    private val _externalState = MutableStateFlow(ExternalSearchState())
    val externalState = _externalState.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            repository.checkAutoProvisioning()
            val cached = repository.loadCachedBooks()
            val downloaded = repository.getDownloadedBookIds()
            val hasToken = repository.hasToken()
            val lastSynced = repository.getLastSyncedAt()
            _state.update {
                it.copy(
                    books = cached,
                    downloadedIds = downloaded,
                    lastSyncedAt = lastSynced,
                    serverUrl = repository.getServerUrl(),
                    hasToken = hasToken
                )
            }
            val oneHourMs = 60L * 60L * 1000L
            if (hasToken && (cached.isEmpty() || System.currentTimeMillis() - lastSynced > oneHourMs)) {
                refresh()
            }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            _state.update { it.copy(isRefreshing = true, error = null) }
            val result = repository.refreshCatalog()
            result.onSuccess { books ->
                _state.update {
                    it.copy(
                        books = books,
                        downloadedIds = repository.getDownloadedBookIds(),
                        lastSyncedAt = repository.getLastSyncedAt(),
                        serverUrl = repository.getServerUrl(),
                        hasToken = repository.hasToken(),
                        isRefreshing = false,
                        error = null
                    )
                }
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        isRefreshing = false,
                        error = err.message ?: "Failed to refresh catalogue"
                    )
                }
            }
        }
    }

    fun saveConfig(serverUrl: String, token: String) {
        repository.saveConfig(serverUrl, token)
        _state.update {
            it.copy(
                serverUrl = repository.getServerUrl(),
                hasToken = repository.hasToken(),
                error = null
            )
        }
        if (repository.hasToken()) {
            refresh()
        }
    }

    fun getTokenForEdit(): String = repository.getToken()

    fun getStorageStats(): Pair<Int, Long> = repository.getStorageStats()

    fun loadCoverIfNeeded(book: CloudBook) {
        if (book.coverUrl == null || _coverFiles.value.containsKey(book.id)) return
        viewModelScope.launch(Dispatchers.IO) {
            val file = repository.getOrFetchEinkCover(book) ?: return@launch
            _coverFiles.update { it + (book.id to file) }
        }
    }

    fun openOrDownload(book: CloudBook, onReady: (OpenBookTarget) -> Unit) {
        viewModelScope.launch {
            val existing = repository.getLocalFile(book)
            if (existing != null) {
                openLocalFile(book, existing, onReady)
                return@launch
            }

            if (_state.value.downloadProgress.containsKey(book.id)) return@launch
            _state.update {
                it.copy(
                    downloadProgress = it.downloadProgress + (book.id to 0.01f),
                    error = null
                )
            }

            val result = repository.downloadBook(book) { progress ->
                _state.update {
                    it.copy(downloadProgress = it.downloadProgress + (book.id to progress))
                }
            }

            _state.update {
                it.copy(
                    downloadProgress = it.downloadProgress - book.id,
                    downloadedIds = repository.getDownloadedBookIds()
                )
            }

            result.onSuccess { file ->
                openLocalFile(book, file, onReady)
            }.onFailure { err ->
                _state.update { it.copy(error = err.message ?: "Download failed") }
            }
        }
    }

    fun removeDownload(book: CloudBook) {
        viewModelScope.launch {
            repository.removeDownload(book)
            _state.update { it.copy(downloadedIds = repository.getDownloadedBookIds()) }
        }
    }

    fun importFile(uri: android.net.Uri, onStatus: (String) -> Unit) {
        viewModelScope.launch {
            _state.update { it.copy(isRefreshing = true, error = null) }
            onStatus("Importing book to Multivac...")
            val res = repository.importLocalUri(uri)
            res.onSuccess { (name, _) ->
                onStatus("Imported $name to Multivac ingest queue")
                _state.update { it.copy(isRefreshing = false, downloadedIds = repository.getDownloadedBookIds()) }
            }.onFailure { err ->
                _state.update { it.copy(isRefreshing = false, error = err.message ?: "Import failed") }
            }
        }
    }

    fun searchExternal(query: String) {
        val clean = query.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            _externalState.update {
                it.copy(
                    query = clean,
                    isSearching = true,
                    error = null,
                    statusMessage = null
                )
            }
            val res = repository.searchExternalSources(clean)
            res.onSuccess { (results, failures) ->
                _externalState.update {
                    it.copy(
                        results = results,
                        failures = failures,
                        isSearching = false,
                        error = null
                    )
                }
            }.onFailure { err ->
                _externalState.update {
                    it.copy(
                        isSearching = false,
                        error = err.message ?: "External search failed"
                    )
                }
            }
        }
    }

    fun acquireExternal(item: ExternalBookResult) {
        viewModelScope.launch {
            _externalState.update {
                it.copy(
                    acquiringKeys = it.acquiringKeys + item.key,
                    error = null,
                    statusMessage = null
                )
            }
            val res = repository.acquireExternalBook(item.sourceId, item.sourceItemId)
            res.onSuccess { job ->
                _externalState.update {
                    it.copy(
                        acquiringKeys = it.acquiringKeys - item.key,
                        acquiredKeys = it.acquiredKeys + item.key,
                        statusMessage = "Queued ${job.title} (${job.status})"
                    )
                }
                refreshExternalJobs()
            }.onFailure { err ->
                _externalState.update {
                    it.copy(
                        acquiringKeys = it.acquiringKeys - item.key,
                        error = err.message ?: "Acquire failed"
                    )
                }
            }
        }
    }

    fun refreshExternalJobs() {
        viewModelScope.launch {
            _externalState.update { it.copy(isLoadingJobs = true) }
            val res = repository.listExternalJobs()
            res.onSuccess { jobs ->
                _externalState.update { it.copy(jobs = jobs, isLoadingJobs = false) }
            }.onFailure { err ->
                _externalState.update {
                    it.copy(
                        isLoadingJobs = false,
                        error = err.message ?: "Failed to load queue"
                    )
                }
            }
        }
    }

    private suspend fun openLocalFile(
        book: CloudBook,
        file: File,
        onReady: (OpenBookTarget) -> Unit
    ) {
        if (file.extension.equals("pdf", ignoreCase = true)) {
            onReady(
                OpenBookTarget.Pdf(
                    filePath = file.absolutePath,
                    title = book.title,
                    progressKey = book.id
                )
            )
        } else {
            val roomId = repository.ensureLocalRoomBook(book, file)
            onReady(OpenBookTarget.Epub(roomId))
        }
    }
}
