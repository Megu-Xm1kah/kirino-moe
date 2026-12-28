package ai.antigem.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.ui.drawer.FocusDialog as Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import coil.decode.SvgDecoder
import coil.request.ImageRequest
import java.io.File
import ai.antigem.theme.LocalWindowColors
import ai.antigem.i18n.L

/**
 * Fullscreen modal image viewer with smooth pinch-to-zoom, panning, double-tap zoom reset,
 * and native image sharing.
 */
@Composable
fun FullScreenImageDialog(
    imageUrl: String,
    title: String = "",
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val windowColors = LocalWindowColors.current
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    val dialogSnackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    val isBoxChat = LocalChatIsBox.current
    val memKey = remember(imageUrl) { ai.antigem.data.remote.HubMediaResolver.normalizeKey(imageUrl) }
    var resolvedUri by remember(imageUrl, isBoxChat) {
        mutableStateOf(if (imageUrl.isNotBlank()) ai.antigem.data.remote.HubMediaResolver.getResolvedUriSync(context, imageUrl, isBoxChat = isBoxChat) else "")
    }

    LaunchedEffect(imageUrl, isBoxChat) {
        if (imageUrl.isNotBlank() && !ai.antigem.data.remote.HubMediaResolver.isLocalOrCached(context, imageUrl, isBoxChat = isBoxChat)) {
            val res = ai.antigem.data.remote.HubMediaResolver.resolveMediaUri(context, imageUrl, isBoxChat = isBoxChat)
            if (res.isNotBlank()) {
                resolvedUri = res
            }
        }
    }

    val isBoxPath = isBoxChat && memKey.startsWith("/")
    var retryNonce by remember(imageUrl, isBoxChat) { mutableIntStateOf(0) }
    // the file may have been (re)written since: resolve again on every retry
    val finalUri = remember(resolvedUri, retryNonce) {
        if (isBoxPath) resolvedUri
        else resolvedUri.ifBlank {
            if (retryNonce == 0) imageUrl
            else ai.antigem.data.remote.HubMediaResolver.getResolvedUriSync(context, imageUrl, isBoxChat = false)
        }
    }
    val coilData: Any? = remember(finalUri, memKey, isBoxChat) {
        val cachedFile = if (isBoxChat) null else ai.antigem.data.remote.HubMediaResolver.cachedFile(memKey)
        when {
            cachedFile != null -> cachedFile
            finalUri.startsWith("data:image/") -> {
                try {
                    val b64 = finalUri.substringAfter("base64,")
                    android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                } catch (_: Exception) {
                    finalUri
                }
            }
            finalUri.isNotBlank() -> finalUri
            else -> null
        }
    }
    val fileStamp = remember(coilData, retryNonce) { ai.antigem.data.remote.HubMediaResolver.fileStampFor(coilData) }
    var isLoading by remember(coilData, fileStamp, retryNonce) { mutableStateOf(coilData != null) }
    var isError by remember(coilData, fileStamp, retryNonce) { mutableStateOf(false) }
    val imageRequest = remember(context, coilData, fileStamp, retryNonce) {
        (coilData ?: imageUrl.takeIf { it.isNotBlank() })?.let { data ->
            ImageRequest.Builder(context)
                .data(data)
                // a Box picture is keyed by its resolved Box URI, never by the bare path a phone picture may share
                .memoryCacheKey(
                    ai.antigem.data.remote.HubMediaResolver.memoryCacheKeyFor(
                        if (isBoxPath) finalUri else memKey,
                        coilData
                    )
                )
                .setHeader("User-Agent", "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36 AntiGem/1.0")
                .decoderFactory(SvgDecoder.Factory())
                .crossfade(false)
                .listener(
                    onStart = { isLoading = true; isError = false },
                    onSuccess = { _, _ -> isLoading = false; isError = false },
                    onError = { _, res ->
                        isLoading = false
                        isError = true
                        android.util.Log.e("FullScreenImageDialog", "Failed to load image $finalUri: ${res.throwable.message}")
                    }
                )
                .build()
        }
    }
    val zoomableModifier = Modifier
        .fillMaxSize()
        .padding(16.dp)
        .graphicsLayer(
            scaleX = scale,
            scaleY = scale,
            translationX = offset.x,
            translationY = offset.y
        )

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(windowColors.terminalBg.copy(alpha = 0.96f))
        ) {
            // Main Zoomable & Pannable Image Area
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onDoubleTap = {
                                if (scale > 1.2f) {
                                    scale = 1f
                                    offset = Offset.Zero
                                } else {
                                    scale = 2.5f
                                }
                            }
                        )
                    }
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            scale = (scale * zoom).coerceIn(0.8f, 5f)
                            if (scale <= 1f) {
                                offset = Offset.Zero
                            } else {
                                offset = Offset(
                                    x = offset.x + pan.x,
                                    y = offset.y + pan.y
                                )
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                when {
                    imageRequest != null && !isError -> AsyncImage(
                        model = imageRequest,
                        contentDescription = title,
                        contentScale = ContentScale.Fit,
                        modifier = zoomableModifier
                    )
                    // a bridge picture still being fetched, or one decoding: nothing to draw yet
                    imageUrl.isNotBlank() -> Unit
                }
                if (isLoading && imageUrl.isNotBlank()) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(28.dp),
                        strokeWidth = 2.dp,
                        color = windowColors.onTerminal(Color.White)
                    )
                }
                if (isError) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Default.BrokenImage,
                            contentDescription = L.components.markdown.failedToLoadImage,
                            tint = windowColors.onTerminal(Color.White),
                            modifier = Modifier.size(36.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        FilledTonalButton(onClick = { retryNonce++ }) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(L.common.retry)
                        }
                    }
                }
            }

            // Top Overlay Bar (Title, Zoom Reset, Share, Close)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .align(Alignment.TopCenter),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .a11yMinTouchTarget(LocalTalkBackOn.current)
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(windowColors.onTerminal(Color.White.copy(alpha = 0.15f)))
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = L.common.close,
                        tint = windowColors.onTerminal(Color.White)
                    )
                }

                Spacer(modifier = Modifier.width(12.dp))

                Text(
                    text = title.ifBlank { L.components.fullScreenImage.imageViewer },
                    color = windowColors.onTerminal(Color.White),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                if (scale != 1f) {
                    IconButton(
                        onClick = {
                            scale = 1f
                            offset = Offset.Zero
                        },
                        modifier = Modifier
                            .a11yMinTouchTarget(LocalTalkBackOn.current)
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(windowColors.onTerminal(Color.White.copy(alpha = 0.12f)))
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = L.components.fullScreenImage.resetZoom,
                            tint = windowColors.onTerminal(Color.White),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                }

                IconButton(
                    onClick = {
                        ImageDownloadHelper.downloadImage(
                            context = context,
                            // a Box picture downloads by its original path, resolved through the Box, not a phone cache key
                            imageSource = if (isBoxPath) imageUrl else finalUri,
                            title = title,
                            coroutineScope = coroutineScope,
                            snackbarHostState = dialogSnackbarHostState,
                            isBoxChat = isBoxChat
                        )
                    },
                    modifier = Modifier
                        .a11yMinTouchTarget(LocalTalkBackOn.current)
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(windowColors.onTerminal(Color.White.copy(alpha = 0.15f)))
                ) {
                    Icon(
                        imageVector = Icons.Default.Download,
                        contentDescription = L.common.download,
                        tint = windowColors.onTerminal(Color.White),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            // In-dialog Snackbar Host
            SnackbarHost(
                hostState = dialogSnackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(16.dp)
            )
        }
    }
}

