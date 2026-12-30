package ai.antigem.ui.components

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import ai.antigem.ui.drawer.FocusDialog as Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.decode.SvgDecoder
import coil.request.ImageRequest
import ai.antigem.theme.LocalWindowColors
import ai.antigem.i18n.L

/**
 * Fullscreen modal image viewer with smooth pinch-to-zoom, panning, double-tap zoom reset,
 * and native downloads.
 */
@Composable
fun FullScreenImageDialog(
    imageUrl: String,
    title: String = "",
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val windowColors = LocalWindowColors.current
    var scale by remember(imageUrl) { mutableFloatStateOf(1f) }
    var offset by remember(imageUrl) { mutableStateOf(Offset.Zero) }
    var controls by remember(imageUrl) { mutableStateOf(true) }
    var details by remember(imageUrl) { mutableStateOf(false) }
    val talkBack = LocalTalkBackOn.current

    val dialogSnackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    val isBoxChat = LocalChatIsBox.current
    val memKey = remember(imageUrl) { ai.antigem.data.remote.HubMediaResolver.normalizeKey(imageUrl) }
    var resolvedUri by remember(imageUrl, isBoxChat) {
        mutableStateOf(if (imageUrl.isNotBlank()) ai.antigem.data.remote.HubMediaResolver.getResolvedUriSync(context, imageUrl, isBoxChat = isBoxChat) else "")
    }

    var retryNonce by remember(imageUrl, isBoxChat) { mutableIntStateOf(0) }
    LaunchedEffect(imageUrl, isBoxChat, retryNonce) {
        if (imageUrl.isNotBlank() && (retryNonce > 0 || !ai.antigem.data.remote.HubMediaResolver.isLocalOrCached(context, imageUrl, isBoxChat = isBoxChat))) {
            val res = ai.antigem.data.remote.HubMediaResolver.resolveMediaUri(context, imageUrl, isBoxChat = isBoxChat)
            if (res.isNotBlank()) {
                resolvedUri = res
            }
        }
    }

    val isBoxPath = isBoxChat && memKey.startsWith("/")
    // the file may have been (re)written since: resolve again on every retry
    val finalUri = remember(imageUrl, isBoxPath, resolvedUri, retryNonce) {
        if (isBoxPath) resolvedUri
        else resolvedUri.ifBlank {
            if (retryNonce == 0) imageUrl
            else ai.antigem.data.remote.HubMediaResolver.getResolvedUriSync(context, imageUrl, isBoxChat = false)
        }
    }
    val coilData: Any? = remember(finalUri, memKey, isBoxChat, retryNonce) {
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
    var isError by remember(coilData, fileStamp, retryNonce, imageUrl) { mutableStateOf(imageUrl.isBlank()) }
    val imageRequest = remember(context, coilData, fileStamp, retryNonce, imageUrl, isBoxPath) {
        (coilData ?: imageUrl.takeIf { it.isNotBlank() })?.let { data ->
            ImageRequest.Builder(context)
                .data(data)
                .size(3072)
                .scale(coil.size.Scale.FIT)
                .apply {
                    if (retryNonce > 0) {
                        memoryCachePolicy(coil.request.CachePolicy.WRITE_ONLY)
                        diskCachePolicy(coil.request.CachePolicy.WRITE_ONLY)
                    }
                }
                // a Box picture is keyed by its resolved Box URI, never by the bare path a phone picture may share
                .memoryCacheKey(
                    ai.antigem.data.remote.HubMediaResolver.memoryCacheKeyFor(
                        if (isBoxPath) finalUri else memKey,
                        coilData,
                        3072
                    )
                )
                .setHeader("User-Agent", "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36 AntiGem/1.0")
                .decoderFactory(SvgDecoder.Factory())
                .crossfade(false)
                .listener(
                    onStart = { isLoading = true; isError = false },
                    onSuccess = { _, _ -> isLoading = false; isError = false },
                    onError = { _, _ ->
                        isLoading = false
                        isError = true
                    }
                )
                .build()
        }
    }
    val zoomableModifier = Modifier
        .fillMaxSize()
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
            decorFitsSystemWindows = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false
        )
    ) {
        val view = LocalView.current
        val window = (view.parent as? DialogWindowProvider)?.window
        val visible = controls || talkBack || isError
        DisposableEffect(window, visible) {
            val bars = window?.let { WindowCompat.getInsetsController(it, view) }
            val types = WindowInsetsCompat.Type.systemBars()
            if (!visible) {
                bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                bars?.hide(types)
            }
            onDispose { if (!visible) bars?.show(types) }
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(windowColors.terminalBg)
        ) {
            // Main Zoomable & Pannable Image Area
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(imageUrl, talkBack) {
                        detectTapGestures(
                            onTap = { if (!talkBack) controls = !controls },
                            onDoubleTap = { point ->
                                if (scale > 1.2f) {
                                    scale = 1f
                                    offset = Offset.Zero
                                } else {
                                    scale = 2.5f
                                    offset = (Offset(size.width / 2f, size.height / 2f) - point) * (scale - 1f)
                                }
                            }
                        )
                    }
                    .pointerInput(imageUrl) {
                        detectTransformGestures { centroid, pan, zoom, _ ->
                            val previous = scale
                            scale = (scale * zoom).coerceIn(1f, 5f)
                            if (scale <= 1f) {
                                offset = Offset.Zero
                            } else {
                                val center = Offset(size.width / 2f, size.height / 2f)
                                val next = offset + pan + (centroid - center - offset) * (1f - scale / previous)
                                val limit = center * (scale - 1f)
                                offset = Offset(next.x.coerceIn(-limit.x, limit.x), next.y.coerceIn(-limit.y, limit.y))
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                when {
                    imageRequest != null && !isError -> AsyncImage(
                        model = imageRequest,
                        contentDescription = title.ifBlank { L.components.fullScreenImage.imageViewer },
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

            if (visible) {
                Row(
                    Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing)
                        .padding(8.dp).align(Alignment.TopCenter),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val button = Modifier.size(48.dp).background(Color.Black.copy(alpha = 0.68f), CircleShape)
                    CompositionLocalProvider(LocalContentColor provides Color.White) {
                        IconButton(onClick = onDismiss, modifier = button) {
                            Icon(Icons.Default.Close, L.common.close)
                        }
                        Spacer(Modifier.weight(1f))
                        if (title.isNotBlank()) {
                            IconButton(onClick = { details = true }, modifier = button) {
                                Icon(Icons.Default.Info, L.common.details)
                            }
                        }
                        if (scale != 1f) {
                            IconButton(onClick = { scale = 1f; offset = Offset.Zero }, modifier = button) {
                                Icon(Icons.Default.FullscreenExit, L.components.fullScreenImage.resetZoom)
                            }
                        }
                        IconButton(onClick = { retryNonce++ }, modifier = button) {
                            Icon(Icons.Default.Refresh, L.common.refresh)
                        }
                        IconButton(
                            onClick = {
                                ImageDownloadHelper.downloadImage(
                                    context = context,
                                    imageSource = if (isBoxPath) imageUrl else finalUri,
                                    title = title,
                                    coroutineScope = coroutineScope,
                                    snackbarHostState = dialogSnackbarHostState,
                                    isBoxChat = isBoxChat
                                )
                            },
                            enabled = imageUrl.isNotBlank() && (isBoxPath || finalUri.isNotBlank()),
                            modifier = button
                        ) {
                            Icon(Icons.Default.Download, L.common.download)
                        }
                    }
                }
            }
            if (details) {
                AlertDialog(
                    onDismissRequest = { details = false },
                    title = { Text(L.common.details) },
                    text = {
                        SelectionContainer {
                            Text(title, Modifier.verticalScroll(rememberScrollState()))
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { details = false }) { Text(L.common.close) }
                    }
                )
            }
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

