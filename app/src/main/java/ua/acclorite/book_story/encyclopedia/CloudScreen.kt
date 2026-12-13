package ua.acclorite.book_story.encyclopedia

import android.graphics.BitmapFactory
import android.os.Parcelable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.parcelize.Parcelize
import ua.acclorite.book_story.presentation.navigator.Screen
import ua.acclorite.book_story.presentation.reader.ReaderScreen
import ua.acclorite.book_story.ui.navigator.LocalNavigator
import java.io.File
import kotlin.math.ceil
import kotlin.math.roundToInt

@Parcelize
object CloudScreen : Screen, Parcelable {

    private const val PAGE_SIZE = 9

    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    override fun Content() {
        val model = hiltViewModel<CloudModel>()
        val navigator = LocalNavigator.current
        val state by model.state.collectAsStateWithLifecycle()
        val covers by model.coverFiles.collectAsStateWithLifecycle()
        val externalState by model.externalState.collectAsStateWithLifecycle()

        var filter by remember { mutableStateOf(CloudFilter.ALL) }
        var sort by remember { mutableStateOf(CloudSort.RECENT) }
        var query by remember { mutableStateOf("") }
        var showSearch by remember { mutableStateOf(false) }
        var showSettings by remember { mutableStateOf(false) }
        var showAcquire by remember { mutableStateOf(false) }
        var detailBook by remember { mutableStateOf<CloudBook?>(null) }
        var pageIndex by remember { mutableIntStateOf(0) }
        var importBanner by remember { mutableStateOf<String?>(null) }

        val importPicker = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument()
        ) { uri ->
            if (uri != null) {
                model.importFile(uri) { msg -> importBanner = msg }
            }
        }

        val filteredBooks = remember(state.books, state.downloadedIds, filter, sort, query) {
            val q = query.trim().lowercase()
            val base = state.books.filter { book ->
                val isDown = state.downloadedIds.contains(book.id)
                val matchesFilter = when (filter) {
                    CloudFilter.ALL -> true
                    CloudFilter.DOWNLOADED -> isDown
                    CloudFilter.CLOUD -> !isDown
                }
                val matchesQuery = q.isEmpty() ||
                    book.title.lowercase().contains(q) ||
                    book.authorLine.lowercase().contains(q) ||
                    (book.seriesName?.lowercase()?.contains(q) == true)
                matchesFilter && matchesQuery
            }
            when (sort) {
                CloudSort.RECENT -> base.sortedByDescending { it.addedAt ?: "" }
                CloudSort.TITLE -> base.sortedBy { it.sortTitle.lowercase() }
                CloudSort.AUTHOR -> base.sortedBy { it.authorLine.lowercase() }
                CloudSort.SERIES -> base.sortedWith(
                    compareBy<CloudBook> { it.seriesName == null }
                        .thenBy { it.seriesName?.lowercase() ?: "" }
                        .thenBy { it.seriesIndex ?: Double.MAX_VALUE }
                        .thenBy { it.sortTitle.lowercase() }
                )
            }
        }

        val totalPages = ceil(filteredBooks.size.toDouble() / PAGE_SIZE).toInt().coerceAtLeast(1)
        if (pageIndex >= totalPages) pageIndex = totalPages - 1

        val pageBooks = remember(filteredBooks, pageIndex) {
            val from = (pageIndex * PAGE_SIZE).coerceAtMost(filteredBooks.size)
            val to = (from + PAGE_SIZE).coerceAtMost(filteredBooks.size)
            filteredBooks.subList(from, to)
        }

        DisposableEffect(Unit) {
            VolumeKeyBus.registerConsumer()
            onDispose { VolumeKeyBus.unregisterConsumer() }
        }

        LaunchedEffect(totalPages) {
            VolumeKeyBus.events.collect { dir ->
                when (dir) {
                    VolumeKeyBus.Direction.PREVIOUS -> {
                        if (pageIndex > 0) pageIndex -= 1
                    }
                    VolumeKeyBus.Direction.NEXT -> {
                        if (pageIndex < totalPages - 1) pageIndex += 1
                    }
                }
            }
        }

        val openTarget: (OpenBookTarget) -> Unit = { target ->
            when (target) {
                is OpenBookTarget.Epub -> navigator.push(ReaderScreen(target.roomBookId))
                is OpenBookTarget.Pdf -> navigator.push(
                    PdfReaderScreen(
                        filePath = target.filePath,
                        title = target.title,
                        progressKey = target.progressKey,
                        author = target.author
                    )
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.White)
                .statusBarsPadding()
        ) {
            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Encyclopedia",
                        color = Color.Black,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold
                    )
                    val subtitle = when {
                        state.isRefreshing -> "Refreshing Multivac library..."
                        !state.hasToken -> "Tap gear to connect Multivac"
                        state.lastSyncedAt > 0L -> "${filteredBooks.size} books · ${state.downloadedIds.size} on device"
                        else -> "${filteredBooks.size} books"
                    }
                    Text(text = subtitle, color = Color(0xFF444444), fontSize = 12.sp)
                }

                IconButton(onClick = {
                    showAcquire = true
                    model.refreshExternalJobs()
                }) {
                    Icon(imageVector = Icons.Default.Add, contentDescription = "Acquire or import book", tint = Color.Black)
                }
                IconButton(onClick = { showSearch = !showSearch; if (!showSearch) query = "" }) {
                    Icon(
                        imageVector = if (showSearch) Icons.Default.Close else Icons.Default.Search,
                        contentDescription = "Search",
                        tint = Color.Black
                    )
                }
                IconButton(onClick = { model.refresh() }, enabled = !state.isRefreshing) {
                    Icon(imageVector = Icons.Default.Refresh, contentDescription = "Refresh", tint = Color.Black)
                }
                IconButton(onClick = { showSettings = true }) {
                    Icon(imageVector = Icons.Default.Settings, contentDescription = "Cloud settings", tint = Color.Black)
                }
            }

            if (showSearch) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it; pageIndex = 0 },
                    placeholder = { Text("Search title, author, series") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                )
            }

            // Filter + Sort bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CloudFilter.entries.forEach { f ->
                    val selected = filter == f
                    Surface(
                        onClick = { filter = f; pageIndex = 0 },
                        color = if (selected) Color.Black else Color.White,
                        border = BorderStroke(1.dp, Color.Black),
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        Text(
                            text = f.label,
                            color = if (selected) Color.White else Color.Black,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                Surface(
                    onClick = {
                        val entries = CloudSort.entries
                        sort = entries[(entries.indexOf(sort) + 1) % entries.size]
                        pageIndex = 0
                    },
                    color = Color.White,
                    border = BorderStroke(1.dp, Color.Black),
                    shape = RoundedCornerShape(4.dp)
                ) {
                    Text(
                        text = "Sort: ${sort.label}",
                        color = Color.Black,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }

            HorizontalDivider(color = Color.Black, thickness = 1.dp)

            state.queueBanner?.let { msg ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFFEEEEEE))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = msg, color = Color.Black, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = { model.dismissQueueBanner() }) {
                        Text("OK", color = Color.Black, fontWeight = FontWeight.Bold)
                    }
                }
            }

            importBanner?.let { msg ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFFEEEEEE))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = msg, color = Color.Black, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = { importBanner = null }) {
                        Text("OK", color = Color.Black, fontWeight = FontWeight.Bold)
                    }
                }
            }

            state.error?.let { err ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFFEEEEEE))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = err, color = Color.Black, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = { showSettings = true }) {
                        Text("Settings", color = Color.Black, fontWeight = FontWeight.Bold)
                    }
                }
            }

            if (filteredBooks.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                        Text(
                            text = if (!state.hasToken) "Connect to Multivac to browse your library" else "No books match",
                            color = Color.Black,
                            fontSize = 16.sp
                        )
                        if (!state.hasToken) {
                            Spacer(modifier = Modifier.height(12.dp))
                            Button(
                                onClick = { showSettings = true },
                                colors = ButtonDefaults.buttonColors(containerColor = Color.Black, contentColor = Color.White)
                            ) {
                                Text("Configure Multivac")
                            }
                        }
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    contentPadding = PaddingValues(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    items(pageBooks, key = { it.id }) { book ->
                        LaunchedEffect(book.id) {
                            model.loadCoverIfNeeded(book)
                        }
                        val isDownloaded = state.downloadedIds.contains(book.id)
                        val progress = state.downloadProgress[book.id]
                        val coverFile = covers[book.id]
                        val fmt = book.preferredFormat()?.format?.uppercase() ?: "NONE"

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, if (isDownloaded) Color.Black else Color(0xFFBBBBBB), RoundedCornerShape(4.dp))
                                .combinedClickable(
                                    onClick = { model.openOrDownload(book, openTarget) },
                                    onLongClick = { detailBook = book }
                                )
                                .padding(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(0.68f)
                                    .background(Color(0xFFF3F3F3))
                                    .border(1.dp, Color(0xFFCCCCCC))
                            ) {
                                CoverImageView(coverFile = coverFile, title = book.title)

                                // Format badge top-left
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .background(Color.White)
                                        .border(1.dp, Color.Black)
                                        .padding(horizontal = 4.dp, vertical = 1.dp)
                                ) {
                                    Text(text = fmt, color = Color.Black, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                }

                                // Downloaded / Cloud badge top-right
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .background(if (isDownloaded) Color.Black else Color.White)
                                        .border(1.dp, Color.Black)
                                        .padding(3.dp)
                                ) {
                                    Icon(
                                        imageVector = if (isDownloaded) Icons.Default.Check else Icons.Default.CloudDownload,
                                        contentDescription = if (isDownloaded) "Downloaded" else "Cloud",
                                        tint = if (isDownloaded) Color.White else Color.Black,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }

                            if (progress != null) {
                                Spacer(modifier = Modifier.height(4.dp))
                                LinearProgressIndicator(
                                    progress = { progress },
                                    color = Color.Black,
                                    trackColor = Color(0xFFDDDDDD),
                                    modifier = Modifier.fillMaxWidth().height(4.dp)
                                )
                            }

                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = book.title,
                                color = Color.Black,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                lineHeight = 16.sp
                            )
                            Text(
                                text = book.seriesLine ?: book.authorLine,
                                color = Color(0xFF444444),
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // Paged footer (volume keys also flip these pages)
                HorizontalDivider(color = Color.Black, thickness = 1.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = { if (pageIndex > 0) pageIndex -= 1 },
                        enabled = pageIndex > 0,
                        border = BorderStroke(1.dp, Color.Black)
                    ) {
                        Text("Prev", color = Color.Black)
                    }
                    Text(
                        text = "Page ${pageIndex + 1} / $totalPages",
                        color = Color.Black,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium
                    )
                    OutlinedButton(
                        onClick = { if (pageIndex < totalPages - 1) pageIndex += 1 },
                        enabled = pageIndex < totalPages - 1,
                        border = BorderStroke(1.dp, Color.Black)
                    ) {
                        Text("Next", color = Color.Black)
                    }
                }
            }
        }

        // Book detail dialog (long-press)
        detailBook?.let { book ->
            val isDownloaded = state.downloadedIds.contains(book.id)
            val fmt = book.preferredFormat()
            AlertDialog(
                onDismissRequest = { detailBook = null },
                containerColor = Color.White,
                title = {
                    Text(text = book.title, color = Color.Black, fontWeight = FontWeight.Bold)
                },
                text = {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        Text(text = book.authorLine, color = Color(0xFF333333), fontWeight = FontWeight.Medium)
                        book.seriesLine?.let {
                            Text(text = it, color = Color(0xFF555555), fontSize = 13.sp)
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        val formatsSummary = book.formats.joinToString(", ") {
                            "${it.format.uppercase()} (${formatBytes(it.size)})"
                        }
                        Text(text = "Formats: $formatsSummary", color = Color.Black, fontSize = 12.sp)
                        book.description?.let { desc ->
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(text = desc, color = Color.Black, fontSize = 13.sp, lineHeight = 18.sp)
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            detailBook = null
                            model.openOrDownload(book, openTarget)
                        },
                        enabled = fmt != null,
                        colors = ButtonDefaults.buttonColors(containerColor = Color.Black, contentColor = Color.White)
                    ) {
                        Text(if (isDownloaded) "Read" else "Download & Read")
                    }
                },
                dismissButton = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (isDownloaded) {
                            OutlinedButton(
                                onClick = {
                                    model.removeDownload(book)
                                    detailBook = null
                                }
                            ) {
                                Text("Remove download", color = Color.Black)
                            }
                        }
                        TextButton(onClick = { detailBook = null }) {
                            Text("Close", color = Color.Black)
                        }
                    }
                }
            )
        }

        // Settings dialog
        if (showSettings) {
            var urlInput by remember { mutableStateOf(state.serverUrl) }
            var tokenInput by remember { mutableStateOf(model.getTokenForEdit()) }
            val (fileCount, totalBytes) = remember(state.downloadedIds) { model.getStorageStats() }
            AlertDialog(
                onDismissRequest = { showSettings = false },
                containerColor = Color.White,
                title = { Text("Multivac Cloud Settings", color = Color.Black, fontWeight = FontWeight.Bold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = urlInput,
                            onValueChange = { urlInput = it },
                            label = { Text("Server URL") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = tokenInput,
                            onValueChange = { tokenInput = it },
                            label = { Text("API Token (prt_...)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = "Storage: $fileCount downloaded (${formatBytes(totalBytes)})",
                            color = Color(0xFF444444),
                            fontSize = 13.sp
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            model.saveConfig(urlInput, tokenInput)
                            showSettings = false
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color.Black, contentColor = Color.White)
                    ) {
                        Text("Save & Refresh")
                    }
                },
                dismissButton = {
                    val ctx = androidx.compose.ui.platform.LocalContext.current
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            showSettings = false
                            BigmeEinkController.openEinkCenter(ctx)
                        }) {
                            Text("E-Ink Center", color = Color.Black)
                        }
                        TextButton(onClick = { showSettings = false }) {
                            Text("Cancel", color = Color.Black)
                        }
                    }
                }
            )
        }

        // External Sources Acquire + Local Upload dialog
        if (showAcquire) {
            var extQuery by remember { mutableStateOf(externalState.query) }
            var showQueueTab by remember { mutableStateOf(false) }

            AlertDialog(
                onDismissRequest = { showAcquire = false },
                containerColor = Color.White,
                title = {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Acquire Books", color = Color.Black, fontWeight = FontWeight.Bold)
                        OutlinedButton(
                            onClick = {
                                showAcquire = false
                                importPicker.launch(arrayOf("*/*"))
                            },
                            border = BorderStroke(1.dp, Color.Black),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text("Upload file", color = Color.Black, fontSize = 12.sp)
                        }
                    }
                },
                text = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(420.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // Tab switcher: Search Sources / Queue
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Surface(
                                onClick = { showQueueTab = false },
                                color = if (!showQueueTab) Color.Black else Color.White,
                                border = BorderStroke(1.dp, Color.Black),
                                shape = RoundedCornerShape(4.dp)
                            ) {
                                Text(
                                    text = "Search",
                                    color = if (!showQueueTab) Color.White else Color.Black,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                            Surface(
                                onClick = {
                                    showQueueTab = true
                                    model.refreshExternalJobs()
                                },
                                color = if (showQueueTab) Color.Black else Color.White,
                                border = BorderStroke(1.dp, Color.Black),
                                shape = RoundedCornerShape(4.dp)
                            ) {
                                Text(
                                    text = "Queue (${externalState.jobs.size})",
                                    color = if (showQueueTab) Color.White else Color.Black,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                        }

                        externalState.statusMessage?.let { msg ->
                            Text(
                                text = msg,
                                color = Color.Black,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Color(0xFFEEEEEE))
                                    .padding(6.dp)
                            )
                        }
                        externalState.error?.let { err ->
                            Text(
                                text = err,
                                color = Color.Black,
                                fontSize = 12.sp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(1.dp, Color.Black)
                                    .padding(6.dp)
                            )
                        }

                        if (!showQueueTab) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedTextField(
                                    value = extQuery,
                                    onValueChange = { extQuery = it },
                                    placeholder = { Text("Title or author (Epublibre, MAM)") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                Button(
                                    onClick = { model.searchExternal(extQuery) },
                                    enabled = !externalState.isSearching && extQuery.isNotBlank(),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = Color.Black,
                                        contentColor = Color.White
                                    ),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp)
                                ) {
                                    Text(if (externalState.isSearching) "..." else "Go")
                                }
                            }

                            if (externalState.failures.isNotEmpty()) {
                                Text(
                                    text = externalState.failures.joinToString(" | "),
                                    color = Color(0xFF444444),
                                    fontSize = 11.sp
                                )
                            }

                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (externalState.isSearching) {
                                    Text("Searching external sources...", color = Color.Black, fontSize = 13.sp)
                                } else if (externalState.results.isEmpty()) {
                                    Text(
                                        text = if (externalState.query.isBlank()) {
                                            "Search Epublibre and MAM to acquire books directly into Multivac."
                                        } else {
                                            "No results found for \"${externalState.query}\"."
                                        },
                                        color = Color(0xFF444444),
                                        fontSize = 13.sp
                                    )
                                } else {
                                    externalState.results.forEach { item ->
                                        val isBusy = externalState.acquiringKeys.contains(item.key)
                                        val isDone = externalState.acquiredKeys.contains(item.key)
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .border(1.dp, Color.Black, RoundedCornerShape(4.dp))
                                                .padding(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Text(
                                                text = item.title,
                                                color = Color.Black,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = item.authorLine,
                                                color = Color(0xFF333333),
                                                fontSize = 12.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween
                                            ) {
                                                val meta = listOfNotNull(
                                                    item.sourceId.uppercase(),
                                                    item.language?.uppercase(),
                                                    item.formats.take(3).joinToString("/").takeIf { it.isNotBlank() }?.uppercase(),
                                                    item.publicationYear?.toString()
                                                ).joinToString(" · ")
                                                Text(
                                                    text = meta,
                                                    color = Color(0xFF555555),
                                                    fontSize = 11.sp,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                Button(
                                                    onClick = { model.acquireExternal(item) },
                                                    enabled = !isBusy && !isDone && item.available,
                                                    colors = ButtonDefaults.buttonColors(
                                                        containerColor = Color.Black,
                                                        contentColor = Color.White
                                                    ),
                                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                                ) {
                                                    Text(
                                                        text = when {
                                                            isDone -> "Queued"
                                                            isBusy -> "..."
                                                            else -> "Acquire"
                                                        },
                                                        fontSize = 12.sp
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            // Queue tab
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (externalState.isLoadingJobs && externalState.jobs.isEmpty()) {
                                    Text("Loading acquisition queue...", color = Color.Black, fontSize = 13.sp)
                                } else if (externalState.jobs.isEmpty()) {
                                    Text("No recent acquisitions.", color = Color(0xFF444444), fontSize = 13.sp)
                                } else {
                                    externalState.jobs.forEach { job ->
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .border(1.dp, Color(0xFFCCCCCC), RoundedCornerShape(4.dp))
                                                .padding(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Text(
                                                text = job.title,
                                                color = Color.Black,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = "${job.sourceId.uppercase()} · ${job.status.uppercase()}",
                                                color = Color(0xFF444444),
                                                fontSize = 11.sp
                                            )
                                            job.error?.let { err ->
                                                Text(text = err, color = Color.Black, fontSize = 11.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (showQueueTab) {
                            OutlinedButton(
                                onClick = {
                                    model.refreshExternalJobs()
                                    model.refresh()
                                },
                                border = BorderStroke(1.dp, Color.Black)
                            ) {
                                Text("Refresh", color = Color.Black)
                            }
                        }
                        TextButton(onClick = { showAcquire = false }) {
                            Text("Close", color = Color.Black)
                        }
                    }
                }
            )
        }
    }
}

@Composable
private fun CoverImageView(coverFile: File?, title: String) {
    val bmp = remember(coverFile?.absolutePath) {
        coverFile?.takeIf { it.isFile }?.let {
            runCatching { BitmapFactory.decodeFile(it.absolutePath) }.getOrNull()
        }
    }
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = title,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize()
        )
    } else {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(8.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = title,
                color = Color(0xFF333333),
                fontSize = 12.sp,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return "${kb.roundToInt()} KB"
    val mb = kb / 1024.0
    return String.format("%.1f MB", mb)
}
