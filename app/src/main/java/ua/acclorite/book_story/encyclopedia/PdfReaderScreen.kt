package ua.acclorite.book_story.encyclopedia

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.os.Parcelable
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.parcelize.Parcelize
import ua.acclorite.book_story.presentation.navigator.Screen
import ua.acclorite.book_story.ui.navigator.LocalNavigator
import java.io.File
import kotlin.math.roundToInt

@Parcelize
data class PdfReaderScreen(
    val filePath: String,
    val title: String,
    val progressKey: String,
    val author: String = ""
) : Screen, Parcelable {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.current
        val context = LocalContext.current
        val lifecycleOwner = LocalLifecycleOwner.current
        val prefs = remember {
            context.getSharedPreferences("encyclopedia_pdf_progress", android.content.Context.MODE_PRIVATE)
        }

        var pageCount by remember { mutableIntStateOf(0) }
        var currentPage by remember { mutableIntStateOf(prefs.getInt("page_$progressKey", 0)) }
        var autoCrop by remember { mutableStateOf(prefs.getBoolean("crop_$progressKey", true)) }
        var contrastBoost by remember { mutableStateOf(prefs.getBoolean("contrast_$progressKey", true)) }
        var showControls by remember { mutableStateOf(false) }
        var showNoteDialog by remember { mutableStateOf(false) }
        var errorText by remember { mutableStateOf<String?>(null) }
        var renderedBitmap by remember { mutableStateOf<Bitmap?>(null) }

        val sessionStartMs by remember(filePath) { mutableLongStateOf(System.currentTimeMillis()) }
        var pagesTurned by remember(filePath) { mutableIntStateOf(0) }
        var lastTrackedPage by remember(filePath) { mutableIntStateOf(-1) }

        val latestPage by rememberUpdatedState(currentPage)
        val latestPageCount by rememberUpdatedState(pageCount)
        val latestPagesTurned by rememberUpdatedState(pagesTurned)

        val rendererHolder = remember(filePath) {
            runCatching {
                val file = File(filePath)
                require(file.isFile) { "PDF file not found: $filePath" }
                val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                val renderer = PdfRenderer(pfd)
                pfd to renderer
            }
        }

        DisposableEffect(filePath) {
            VolumeKeyBus.registerConsumer()
            rendererHolder.onSuccess { (_, renderer) ->
                pageCount = renderer.pageCount
                if (currentPage >= renderer.pageCount) {
                    currentPage = (renderer.pageCount - 1).coerceAtLeast(0)
                }
            }.onFailure {
                errorText = it.message ?: "Failed to open PDF"
            }

            onDispose {
                VolumeKeyBus.unregisterConsumer()
                val total = latestPageCount
                if (total > 0) {
                    val page1 = (latestPage + 1).coerceIn(1, total)
                    NowReadingSync.publish(
                        context = context,
                        bookId = progressKey,
                        title = title,
                        author = author,
                        format = "pdf",
                        percent = page1.toFloat() / total.toFloat(),
                        location = "page:$page1",
                        page = page1,
                        totalPages = total
                    )
                }
                NowReadingSync.recordSession(
                    context = context,
                    bookId = progressKey,
                    startedAtMs = sessionStartMs,
                    endedAtMs = System.currentTimeMillis(),
                    pagesTurned = latestPagesTurned
                )
                renderedBitmap?.recycle()
                renderedBitmap = null
                rendererHolder.onSuccess { (pfd, renderer) ->
                    runCatching { renderer.close() }
                    runCatching { pfd.close() }
                }
            }
        }

        DisposableEffect(lifecycleOwner, filePath) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_PAUSE) {
                    val total = latestPageCount
                    if (total > 0) {
                        val page1 = (latestPage + 1).coerceIn(1, total)
                        NowReadingSync.publish(
                            context = context,
                            bookId = progressKey,
                            title = title,
                            author = author,
                            format = "pdf",
                            percent = page1.toFloat() / total.toFloat(),
                            location = "page:$page1",
                            page = page1,
                            totalPages = total
                        )
                    }
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(observer)
            }
        }

        var turnsSinceRefresh by remember(filePath) { mutableIntStateOf(0) }
        LaunchedEffect(currentPage) {
            if (pageCount > 0) {
                if (lastTrackedPage != -1 && lastTrackedPage != currentPage) {
                    pagesTurned += 1
                }
                lastTrackedPage = currentPage
                turnsSinceRefresh += 1
                if (turnsSinceRefresh >= BigmeEinkController.DEFAULT_PDF_FULL_REFRESH_PAGES) {
                    turnsSinceRefresh = 0
                    BigmeEinkController.forceGlobalRefresh(context)
                }
            }
        }

        LaunchedEffect(currentPage, pageCount) {
            if (pageCount > 0) {
                prefs.edit()
                    .putInt("page_$progressKey", currentPage)
                    .putInt("total_$progressKey", pageCount)
                    .apply()
                val page1 = (currentPage + 1).coerceIn(1, pageCount)
                val pct = page1.toFloat() / pageCount.toFloat()
                NowReadingSync.broadcast(
                    context = context,
                    bookId = progressKey,
                    title = title,
                    author = author,
                    format = "pdf",
                    percent = pct,
                    page = page1,
                    totalPages = pageCount
                )
                delay(1500L)
                NowReadingSync.publish(
                    context = context,
                    bookId = progressKey,
                    title = title,
                    author = author,
                    format = "pdf",
                    percent = pct,
                    location = "page:$page1",
                    page = page1,
                    totalPages = pageCount
                )
            }
        }

        LaunchedEffect(autoCrop, contrastBoost) {
            prefs.edit()
                .putBoolean("crop_$progressKey", autoCrop)
                .putBoolean("contrast_$progressKey", contrastBoost)
                .apply()
        }

        LaunchedEffect(pageCount) {
            VolumeKeyBus.events.collect { dir ->
                if (pageCount <= 0) return@collect
                when (dir) {
                    VolumeKeyBus.Direction.PREVIOUS -> {
                        if (currentPage > 0) currentPage -= 1
                    }
                    VolumeKeyBus.Direction.NEXT -> {
                        if (currentPage < pageCount - 1) currentPage += 1
                    }
                }
            }
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.White)
        ) {
            val density = LocalDensity.current
            val targetWidthPx = with(density) { maxWidth.toPx().roundToInt().coerceAtLeast(600) }
            val targetHeightPx = with(density) { maxHeight.toPx().roundToInt().coerceAtLeast(800) }

            LaunchedEffect(currentPage, autoCrop, contrastBoost, targetWidthPx, targetHeightPx, pageCount) {
                val renderer = rendererHolder.getOrNull()?.second ?: return@LaunchedEffect
                if (pageCount <= 0 || currentPage !in 0 until pageCount) return@LaunchedEffect
                val nextBitmap = withContext(Dispatchers.IO) {
                    renderPdfPageForEink(
                        renderer = renderer,
                        pageIndex = currentPage,
                        targetWidth = targetWidthPx,
                        targetHeight = targetHeightPx,
                        autoCrop = autoCrop,
                        contrastBoost = contrastBoost
                    )
                }
                val old = renderedBitmap
                renderedBitmap = nextBitmap
                old?.recycle()
            }

            if (errorText != null) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(text = errorText ?: "Error", color = Color.Black, fontSize = 18.sp)
                    Spacer(modifier = Modifier.height(16.dp))
                    OutlinedButton(onClick = { navigator.pop() }) {
                        Text("Back", color = Color.Black)
                    }
                }
            } else {
                val bmp = renderedBitmap
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(pageCount) {
                            detectTapGestures { offset ->
                                val w = size.width.toFloat().coerceAtLeast(1f)
                                val frac = offset.x / w
                                when {
                                    frac < 0.30f -> {
                                        if (currentPage > 0) currentPage -= 1
                                    }
                                    frac > 0.70f -> {
                                        if (currentPage < pageCount - 1) currentPage += 1
                                    }
                                    else -> {
                                        showControls = !showControls
                                    }
                                }
                            }
                        }
                ) {
                    if (bmp != null && !bmp.isRecycled) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Page ${currentPage + 1}",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    // Minimal e-ink footer progress line
                    if (!showControls && pageCount > 0) {
                        val pct = (((currentPage + 1).toFloat() / pageCount.toFloat()) * 100f).roundToInt()
                        Text(
                            text = "${currentPage + 1} / $pageCount  ($pct%)",
                            color = Color(0xFF333333),
                            fontSize = 12.sp,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .navigationBarsPadding()
                                .padding(horizontal = 12.dp, vertical = 4.dp)
                        )
                    }
                }

                if (showControls) {
                    // Top bar
                    Column(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .background(Color.White)
                            .statusBarsPadding()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(onClick = { navigator.pop() }) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back",
                                    tint = Color.Black
                                )
                            }
                            Text(
                                text = title,
                                color = Color.Black,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = { showNoteDialog = true }) {
                                Icon(
                                    imageVector = Icons.Default.EditNote,
                                    contentDescription = "Add note or highlight",
                                    tint = Color.Black
                                )
                            }
                        }
                        HorizontalDivider(color = Color.Black, thickness = 1.dp)
                    }

                    // Bottom bar
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .background(Color.White)
                            .navigationBarsPadding()
                    ) {
                        HorizontalDivider(color = Color.Black, thickness = 1.dp)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp)
                        ) {
                            if (pageCount > 1) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("Page ${currentPage + 1} of $pageCount", color = Color.Black, fontSize = 14.sp)
                                    val pct = (((currentPage + 1).toFloat() / pageCount.toFloat()) * 100f).roundToInt()
                                    Text("$pct%", color = Color.Black, fontSize = 14.sp)
                                }
                                Slider(
                                    value = currentPage.toFloat(),
                                    onValueChange = { currentPage = it.roundToInt().coerceIn(0, pageCount - 1) },
                                    valueRange = 0f..(pageCount - 1).coerceAtLeast(1).toFloat(),
                                    colors = SliderDefaults.colors(
                                        thumbColor = Color.Black,
                                        activeTrackColor = Color.Black,
                                        inactiveTrackColor = Color(0xFFCCCCCC)
                                    )
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { autoCrop = !autoCrop },
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        containerColor = if (autoCrop) Color.Black else Color.White,
                                        contentColor = if (autoCrop) Color.White else Color.Black
                                    )
                                ) {
                                    Text(if (autoCrop) "Auto-Crop: ON" else "Auto-Crop: OFF")
                                }
                                OutlinedButton(
                                    onClick = { contrastBoost = !contrastBoost },
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        containerColor = if (contrastBoost) Color.Black else Color.White,
                                        contentColor = if (contrastBoost) Color.White else Color.Black
                                    )
                                ) {
                                    Text(if (contrastBoost) "Darken: ON" else "Darken: OFF")
                                }
                                OutlinedButton(
                                    onClick = { BigmeEinkController.forceGlobalRefresh(context) },
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        containerColor = Color.White,
                                        contentColor = Color.Black
                                    )
                                ) {
                                    Text("Flash")
                                }
                                OutlinedButton(
                                    onClick = { BigmeEinkController.openEinkCenter(context) },
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        containerColor = Color.White,
                                        contentColor = Color.Black
                                    )
                                ) {
                                    Text("E-Ink")
                                }
                            }
                        }
                    }
                }

                if (showNoteDialog) {
                    var quoteInput by remember { mutableStateOf("") }
                    var noteInput by remember { mutableStateOf("") }
                    val page1 = (currentPage + 1).coerceAtLeast(1)
                    AlertDialog(
                        onDismissRequest = { showNoteDialog = false },
                        containerColor = Color.White,
                        title = {
                            Text(
                                text = "Page $page1 Highlight / Note",
                                color = Color.Black,
                                fontWeight = FontWeight.Bold
                            )
                        },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedTextField(
                                    value = quoteInput,
                                    onValueChange = { quoteInput = it },
                                    label = { Text("Highlight text (optional)") },
                                    maxLines = 4,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = noteInput,
                                    onValueChange = { noteInput = it },
                                    label = { Text("Note") },
                                    maxLines = 4,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        },
                        confirmButton = {
                            Button(
                                onClick = {
                                    val textVal = quoteInput.trim().ifEmpty { noteInput.trim() }
                                    val noteVal = if (quoteInput.isNotBlank()) noteInput.trim().takeIf { it.isNotEmpty() } else null
                                    if (textVal.isNotEmpty()) {
                                        NowReadingSync.saveHighlight(
                                            context = context,
                                            bookId = progressKey,
                                            text = textVal,
                                            note = noteVal,
                                            location = "page:$page1",
                                            chapter = "Page $page1"
                                        )
                                        Toast.makeText(context, "Highlight saved", Toast.LENGTH_SHORT).show()
                                    }
                                    showNoteDialog = false
                                },
                                enabled = quoteInput.isNotBlank() || noteInput.isNotBlank(),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color.Black,
                                    contentColor = Color.White
                                )
                            ) {
                                Text("Save")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showNoteDialog = false }) {
                                Text("Cancel", color = Color.Black)
                            }
                        }
                    )
                }
            }
        }
    }
}

private fun renderPdfPageForEink(
    renderer: PdfRenderer,
    pageIndex: Int,
    targetWidth: Int,
    targetHeight: Int,
    autoCrop: Boolean,
    contrastBoost: Boolean
): Bitmap {
    val page = renderer.openPage(pageIndex)
    try {
        val pageW = page.width.coerceAtLeast(1)
        val pageH = page.height.coerceAtLeast(1)
        // Render at high resolution so cropping stays sharp on 300 ppi e-ink
        val scale = maxOf(targetWidth.toFloat() / pageW, targetHeight.toFloat() / pageH).coerceIn(1f, 3f)
        val bmpW = (pageW * scale).roundToInt().coerceAtMost(2400)
        val bmpH = (pageH * scale).roundToInt().coerceAtMost(3200)

        val raw = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        raw.eraseColor(android.graphics.Color.WHITE)
        page.render(raw, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

        val cropped = if (autoCrop) {
            val bounds = detectContentBounds(raw)
            if (bounds != null && bounds.width() > bmpW / 4 && bounds.height() > bmpH / 4) {
                val out = Bitmap.createBitmap(raw, bounds.left, bounds.top, bounds.width(), bounds.height())
                raw.recycle()
                out
            } else {
                raw
            }
        } else {
            raw
        }

        // Convert to grayscale and optionally boost text contrast for crisp e-ink
        val finalBmp = Bitmap.createBitmap(cropped.width, cropped.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(finalBmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val cm = ColorMatrix().apply { setSaturation(0f) }
        if (contrastBoost) {
            val contrast = 1.25f
            val translate = (-0.5f * contrast + 0.5f) * 255f
            cm.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        contrast, 0f, 0f, 0f, translate,
                        0f, contrast, 0f, 0f, translate,
                        0f, 0f, contrast, 0f, translate,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }
        paint.colorFilter = ColorMatrixColorFilter(cm)
        canvas.drawBitmap(cropped, 0f, 0f, paint)
        cropped.recycle()
        return finalBmp
    } finally {
        page.close()
    }
}

private fun detectContentBounds(bitmap: Bitmap): Rect? {
    val w = bitmap.width
    val h = bitmap.height
    val step = 4
    var minX = w
    var maxX = 0
    var minY = h
    var maxY = 0
    var found = false

    val row = IntArray(w)
    var y = 0
    while (y < h) {
        bitmap.getPixels(row, 0, w, 0, y, w, 1)
        var x = 0
        while (x < w) {
            val c = row[x]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            if (r < 242 || g < 242 || b < 242) {
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
                found = true
            }
            x += step
        }
        y += step
    }
    if (!found) return null
    val pad = (w * 0.025f).roundToInt().coerceAtLeast(16)
    return Rect(
        (minX - pad).coerceAtLeast(0),
        (minY - pad).coerceAtLeast(0),
        (maxX + pad).coerceAtMost(w),
        (maxY + pad).coerceAtMost(h)
    )
}
