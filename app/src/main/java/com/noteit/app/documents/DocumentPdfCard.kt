package com.noteit.app.documents

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.noteit.app.ui.theme.LocalDocumentTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun DocumentPdfCard(
    block: TextBlock,
    store: DocumentStore,
    onFocused: () -> Unit,
    onPickPdf: () -> Unit,
    onCaptionChange: (String) -> Unit,
    onOpenReader: (attachmentName: String, title: String) -> Unit,
    onDelete: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val docTheme = LocalDocumentTheme.current
    val context = LocalContext.current
    var thumbFile by remember(block.attachment) { mutableStateOf<File?>(null) }

    LaunchedEffect(block.attachment) {
        val name = block.attachment ?: return@LaunchedEffect
        thumbFile = store.pdfThumbnailFile(name)
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = docTheme.elevatedSurface.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, docTheme.hairlineBorder),
        modifier = modifier.fillMaxWidth().padding(vertical = 4.dp)
    ) {
        if (block.attachment == null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = onPickPdf,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.PictureAsPdf, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Choose PDF")
                }
                if (onDelete != null) {
                    IconButton(onClick = onDelete, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Default.DeleteOutline, "Remove PDF", tint = docTheme.dangerColor, modifier = Modifier.size(18.dp))
                    }
                }
            }
        } else {
            val fileName = block.text.ifBlank { block.attachment }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onFocused(); onOpenReader(block.attachment, fileName) }
                    .padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(width = 62.dp, height = 80.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(docTheme.editorCanvas)
                ) {
                    if (thumbFile != null) {
                        AsyncImage(
                            model = ImageRequest.Builder(context)
                                .data(thumbFile)
                                .size(240, 320)
                                .memoryCachePolicy(CachePolicy.DISABLED)
                                .bitmapConfig(Bitmap.Config.RGB_565)
                                .build(),
                            contentDescription = "PDF preview",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(
                            Icons.Default.PictureAsPdf,
                            contentDescription = null,
                            tint = docTheme.dangerColor,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    BasicTextField(
                        value = block.text,
                        onValueChange = onCaptionChange,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            fontFamily = docTheme.editorFontFamily,
                            fontWeight = FontWeight.Medium,
                            color = docTheme.bodyTextColor
                        ),
                        cursorBrush = SolidColor(docTheme.linkColor),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { if (it.isFocused) onFocused() },
                        decorationBox = { inner ->
                            Box {
                                if (block.text.isEmpty()) {
                                    Text(
                                        "PDF attachment",
                                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = docTheme.editorFontFamily),
                                        color = docTheme.mutedTextColor
                                    )
                                }
                                inner()
                            }
                        }
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = docTheme.activePillBackground
                        ) {
                            Text(
                                text = if (block.pdfPageCount == 1) "1 page" else "${block.pdfPageCount} pages",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.editorFontFamily),
                                color = docTheme.activePillContent,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                        Text(
                            "Tap to read",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
                            color = docTheme.linkColor
                        )
                    }
                }
                Row {
                    IconButton(
                        onClick = {
                            runCatching { shareOrOpenPdf(context, store.attachment(block.attachment), openOnly = false) }
                        },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(Icons.Default.Share, "Share PDF", tint = docTheme.mutedTextColor, modifier = Modifier.size(17.dp))
                    }
                    IconButton(
                        onClick = {
                            runCatching { shareOrOpenPdf(context, store.attachment(block.attachment), openOnly = true) }
                        },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, "Open externally", tint = docTheme.mutedTextColor, modifier = Modifier.size(17.dp))
                    }
                    if (onDelete != null) {
                        IconButton(onClick = onDelete, modifier = Modifier.size(30.dp)) {
                            Icon(Icons.Default.DeleteOutline, "Remove PDF", tint = docTheme.dangerColor, modifier = Modifier.size(17.dp))
                        }
                    }
                }
            }
        }
    }
}

private fun shareOrOpenPdf(context: Context, file: File, openOnly: Boolean) {
    if (!file.exists()) return
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = if (openOnly) {
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/pdf")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    } else {
        Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
    context.startActivity(Intent.createChooser(intent, if (openOnly) "Open PDF" else "Share PDF"))
}

/**
 * Built-in lazy PDF reader dialog: opens one PdfRenderer, renders only the currently visible page
 * into a bounded bitmap, supports pinch-to-zoom & pan, and recycles/closes everything on dispose.
 */
@Composable
fun DocumentPdfReaderDialog(
    file: File,
    title: String,
    onDismiss: () -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    val context = LocalContext.current
    var pageIndex by remember(file.absolutePath) { mutableIntStateOf(0) }
    var pageCount by remember(file.absolutePath) { mutableIntStateOf(0) }
    var renderedBitmap by remember(file.absolutePath) { mutableStateOf<Bitmap?>(null) }
    var loadError by remember(file.absolutePath) { mutableStateOf<String?>(null) }
    var scale by remember(pageIndex) { mutableFloatStateOf(1f) }
    var offsetX by remember(pageIndex) { mutableFloatStateOf(0f) }
    var offsetY by remember(pageIndex) { mutableFloatStateOf(0f) }

    val rendererHolder = remember(file.absolutePath) { arrayOfNulls<PdfRenderer>(1) }
    val pfdHolder = remember(file.absolutePath) { arrayOfNulls<ParcelFileDescriptor>(1) }
    val renderLock = remember(file.absolutePath) { Any() }

    DisposableEffect(file.absolutePath) {
        onDispose {
            val bmp = renderedBitmap
            renderedBitmap = null
            synchronized(renderLock) {
                runCatching { rendererHolder[0]?.close() }
                runCatching { pfdHolder[0]?.close() }
                rendererHolder[0] = null
                pfdHolder[0] = null
            }
            bmp?.recycle()
        }
    }

    LaunchedEffect(file.absolutePath, pageIndex) {
        val next = withContext(Dispatchers.IO) {
            synchronized(renderLock) {
                try {
                    if (rendererHolder[0] == null) {
                        val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                        pfdHolder[0] = pfd
                        rendererHolder[0] = PdfRenderer(pfd)
                    }
                    val renderer = rendererHolder[0] ?: return@withContext null
                    val total = renderer.pageCount
                    if (total <= 0) return@withContext 0 to null
                    val safeIdx = pageIndex.coerceIn(0, total - 1)
                    renderer.openPage(safeIdx).use { page ->
                        val maxW = 1440f
                        val ratio = (maxW / page.width.coerceAtLeast(1)).coerceIn(1f, 2.5f)
                        val w = (page.width * ratio).toInt().coerceAtLeast(1)
                        val h = (page.height * ratio).toInt().coerceAtLeast(1)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        Canvas(bmp).drawColor(AndroidColor.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        total to bmp
                    }
                } catch (e: Throwable) {
                    loadError = "Could not render PDF: ${e.message}"
                    null
                }
            }
        }
        if (next != null) {
            pageCount = next.first
            val old = renderedBitmap
            renderedBitmap = next.second
            old?.recycle()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = docTheme.editorCanvas,
            modifier = Modifier.fillMaxSize()
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(docTheme.railBackground)
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, "Close PDF reader", tint = docTheme.bodyTextColor)
                    }
                    Text(
                        title.ifBlank { "PDF Document" },
                        style = MaterialTheme.typography.titleSmall.copy(fontFamily = docTheme.chromeFontFamily),
                        color = docTheme.bodyTextColor,
                        maxLines = 1,
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
                    )
                    IconButton(onClick = { runCatching { shareOrOpenPdf(context, file, openOnly = true) } }) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, "Open externally", tint = docTheme.mutedTextColor)
                    }
                }
                HorizontalDivider(color = docTheme.hairlineBorder)

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.25f))
                        .pointerInput(pageIndex) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                val nextScale = (scale * zoom).coerceIn(1f, 3f)
                                scale = nextScale
                                if (nextScale > 1f) {
                                    offsetX += pan.x
                                    offsetY += pan.y
                                } else {
                                    offsetX = 0f
                                    offsetY = 0f
                                }
                            }
                        }
                ) {
                    when {
                        loadError != null -> Text(loadError!!, color = docTheme.dangerColor)
                        renderedBitmap != null -> {
                            Image(
                                bitmap = renderedBitmap!!.asImageBitmap(),
                                contentDescription = "PDF page ${pageIndex + 1}",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(12.dp)
                                    .graphicsLayer {
                                        scaleX = scale
                                        scaleY = scale
                                        translationX = offsetX
                                        translationY = offsetY
                                    }
                            )
                        }
                        else -> CircularProgressIndicator(color = docTheme.linkColor)
                    }
                }

                HorizontalDivider(color = docTheme.hairlineBorder)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(docTheme.railBackground)
                        .padding(vertical = 6.dp)
                ) {
                    IconButton(
                        enabled = pageIndex > 0,
                        onClick = { pageIndex = (pageIndex - 1).coerceAtLeast(0) }
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                            "Previous page",
                            tint = if (pageIndex > 0) docTheme.bodyTextColor else docTheme.mutedTextColor.copy(alpha = 0.35f)
                        )
                    }
                    Text(
                        text = if (pageCount > 0) "Page ${pageIndex + 1} / $pageCount" else "Loading…",
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = docTheme.editorFontFamily),
                        color = docTheme.bodyTextColor,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                    IconButton(
                        enabled = pageIndex < pageCount - 1,
                        onClick = { pageIndex = (pageIndex + 1).coerceAtMost((pageCount - 1).coerceAtLeast(0)) }
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            "Next page",
                            tint = if (pageIndex < pageCount - 1) docTheme.bodyTextColor else docTheme.mutedTextColor.copy(alpha = 0.35f)
                        )
                    }
                }
            }
        }
    }
}
