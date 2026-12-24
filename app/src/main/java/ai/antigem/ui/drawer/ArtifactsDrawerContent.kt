package ai.antigem.ui.drawer

import android.content.Context
import androidx.compose.animation.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import ai.antigem.domain.model.ArtifactSnapshot
import ai.antigem.theme.LocalWindowColors
import ai.antigem.ui.components.ArtifactDownloadHelper
import ai.antigem.ui.components.FullScreenImageDialog
import ai.antigem.ui.components.LocalChatIsBox
import ai.antigem.ui.components.LocalFileLinkHandler
import ai.antigem.ui.components.LocalSnackbarHostState
import ai.antigem.ui.components.a11yMinTouchTarget
import ai.antigem.ui.components.rememberTalkBackOn
import kotlinx.coroutines.launch
import java.io.File
import ai.antigem.i18n.L
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics

@Composable
fun ArtifactsDrawerContent(
    artifacts: List<ArtifactSnapshot>,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val windowColors = LocalWindowColors.current
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = LocalSnackbarHostState.current
    val fileLinkHandler = LocalFileLinkHandler.current
    val talkBackOn = rememberTalkBackOn()
    val isBoxChat = LocalChatIsBox.current

    var selectedImageForPreview by remember { mutableStateOf<ArtifactSnapshot?>(null) }
    val imageArtifacts = remember(artifacts) { artifacts.filter { isImageArtifact(it) } }
    val fileArtifacts = remember(artifacts) { artifacts.filterNot { isImageArtifact(it) } }
    val imageRows = remember(imageArtifacts) { imageArtifacts.chunked(3) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .navigationBarsPadding()
    ) {
        // Top Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(windowColors.primary.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Layers,
                    contentDescription = null,
                    tint = windowColors.primary,
                    modifier = Modifier.size(20.dp)
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.semantics(mergeDescendants = true) { heading() }
                ) {
                    Text(
                        text = L.drawer.artifactsDrawer.artifacts,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = windowColors.primary.copy(alpha = 0.18f),
                        border = BorderStroke(0.8.dp, windowColors.primary.copy(alpha = 0.35f))
                    ) {
                        Text(
                            text = "${artifacts.size}",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = windowColors.primary,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }
                Text(
                    text = L.drawer.artifactsDrawer.generatedFilesPlansMedia,
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                )
            }

            IconButton(
                onClick = onClose,
                modifier = Modifier.a11yMinTouchTarget(talkBackOn).size(32.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = L.common.close,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        HorizontalDivider(
            thickness = 0.8.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
        )

        // Artifacts List or Empty State
        if (artifacts.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.FolderOpen,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                        modifier = Modifier.size(48.dp)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = L.drawer.artifactsDrawer.noArtifactsGeneratedYet,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = L.drawer.artifactsDrawer.plansWalkthroughsAndGeneratedImagesWill,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (imageArtifacts.isNotEmpty()) {
                    item(key = "images_header") {
                        Text(
                            text = if (imageArtifacts.size == 1) "1 image" else "${imageArtifacts.size} images",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                            modifier = Modifier.padding(start = 2.dp, bottom = 2.dp)
                        )
                    }
                    items(imageRows.size, key = { "imgrow_$it" }) { rowIndex ->
                        val row = imageRows[rowIndex]
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            row.forEach { artifact ->
                                ArtifactImageTile(
                                    artifact = artifact,
                                    talkBackOn = talkBackOn,
                                    onOpen = { selectedImageForPreview = artifact },
                                    onDownload = {
                                        ArtifactDownloadHelper.downloadArtifact(
                                            context = context,
                                            artifact = artifact,
                                            coroutineScope = coroutineScope,
                                            snackbarHostState = snackbarHostState,
                                            isBoxChat = isBoxChat
                                        )
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            // fill the rest of a partial last row so every tile keeps its square proportions
                            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
                if (fileArtifacts.isNotEmpty()) {
                    item(key = "files_header") {
                        Text(
                            text = if (fileArtifacts.size == 1) "1 file" else "${fileArtifacts.size} files",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                            modifier = Modifier.padding(start = 2.dp, top = if (imageArtifacts.isNotEmpty()) 8.dp else 0.dp, bottom = 2.dp)
                        )
                    }
                    items(fileArtifacts, key = { "file_${it.absoluteUri.ifBlank { it.name }}" }) { artifact ->
                        ArtifactCardItem(
                            artifact = artifact,
                            talkBackOn = talkBackOn,
                            onOpen = { fileLinkHandler.onOpenFile(artifact.absoluteUri.ifBlank { artifact.name }) },
                            onDownload = {
                                ArtifactDownloadHelper.downloadArtifact(
                                    context = context,
                                    artifact = artifact,
                                    coroutineScope = coroutineScope,
                                    snackbarHostState = snackbarHostState,
                                    isBoxChat = isBoxChat
                                )
                            }
                        )
                    }
                }
            }
        }
    }

    // Full-screen Image Viewer
    selectedImageForPreview?.let { imgArtifact ->
        FullScreenImageDialog(
            imageUrl = imgArtifact.absoluteUri.ifBlank { imgArtifact.name },
            title = imgArtifact.name,
            onDismiss = { selectedImageForPreview = null }
        )
    }
}

/** One square thumbnail tile of the 3-column image grid: tap opens the full-screen preview, corner button downloads. */
@Composable
private fun ArtifactImageTile(
    artifact: ArtifactSnapshot,
    talkBackOn: Boolean,
    onOpen: () -> Unit,
    onDownload: () -> Unit,
    modifier: Modifier = Modifier
) {
    val rawUri = artifact.absoluteUri.ifBlank { artifact.name }
    val resolvedModel = if (rawUri.startsWith("file://")) File(rawUri.removePrefix("file://")) else rawUri
    val name = artifact.name.substringAfterLast("/").ifBlank { artifact.absoluteUri.substringAfterLast("/") }
    Box(
        modifier = modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClickLabel = L.common.open) { onOpen() }
    ) {
        AsyncImage(
            model = ImageRequest.Builder(LocalContext.current)
                .data(resolvedModel)
                .crossfade(true)
                .build(),
            contentDescription = name.ifBlank { artifact.name },
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
        // tiny filename overlay along the bottom, on a soft gradient so it stays readable over any image
        Box(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .height(24.dp)
                .background(
                    androidx.compose.ui.graphics.Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.62f))
                    )
                )
        ) {
            Text(
                text = name,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Medium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.BottomStart).padding(horizontal = 6.dp, vertical = 4.dp)
            )
        }
        // small download button in the corner
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(4.dp)
                .size(24.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.5f))
                .clickable(role = Role.Button, onClickLabel = L.drawer.artifactsDrawer.downloadNameToDownloads(name)) { onDownload() },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Outlined.Download,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}

@Composable
private fun ArtifactCardItem(
    artifact: ArtifactSnapshot,
    talkBackOn: Boolean,
    onOpen: () -> Unit,
    onDownload: () -> Unit,
    modifier: Modifier = Modifier
) {
    val windowColors = LocalWindowColors.current
    val isImage = isImageArtifact(artifact)
    val isPlan = artifact.name.contains("plan", ignoreCase = true) || artifact.absoluteUri.contains("plan", ignoreCase = true)
    val isWalkthrough = artifact.name.contains("walkthrough", ignoreCase = true) || artifact.absoluteUri.contains("walkthrough", ignoreCase = true)

    val displayTitle = if (isPlan) {
        L.drawer.artifactsDrawer.implementationPlan
    } else if (isWalkthrough) {
        L.drawer.artifactsDrawer.walkthrough
    } else if (artifact.name.isNotBlank()) {
        val clean = artifact.name.substringAfterLast("/").replace("_", " ").replace("-", " ")
        clean.split(" ").filter { it.isNotBlank() }.joinToString(" ") { word -> word.replaceFirstChar { it.uppercase() } }
    } else {
        artifact.absoluteUri.substringAfterLast("/")
    }

    val subtitle = if (artifact.name.isNotBlank()) {
        artifact.name.substringAfterLast("/")
    } else {
        artifact.absoluteUri.substringAfterLast("/")
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClickLabel = L.common.open) { onOpen() },
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Leading Thumbnail / Icon
                if (isImage) {
                    val rawUri = artifact.absoluteUri.ifBlank { artifact.name }
                    val resolvedModel = if (rawUri.startsWith("file://")) File(rawUri.removePrefix("file://")) else rawUri
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerLowest),
                        contentAlignment = Alignment.Center
                    ) {
                        AsyncImage(
                            model = ImageRequest.Builder(LocalContext.current)
                                .data(resolvedModel)
                                .crossfade(true)
                                .build(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                } else {
                    val (icon, bgTint, iconTint) = when {
                        isPlan -> Triple(Icons.Outlined.AutoAwesome, windowColors.primary.copy(alpha = 0.16f), windowColors.primary)
                        isWalkthrough -> Triple(Icons.Outlined.Description, windowColors.info.copy(alpha = 0.16f), windowColors.info)
                        else -> Triple(Icons.AutoMirrored.Outlined.InsertDriveFile, windowColors.accentTeal.copy(alpha = 0.16f), windowColors.accentTeal)
                    }
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(bgTint),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = iconTint,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(10.dp))

                // Title and Subtitle
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = displayTitle,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (subtitle.isNotBlank() && subtitle != displayTitle) {
                        Text(
                            text = subtitle,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Download Button
                IconButton(
                    onClick = onDownload,
                    modifier = Modifier
                        .a11yMinTouchTarget(talkBackOn)
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Download,
                        contentDescription = L.drawer.artifactsDrawer.downloadNameToDownloads(displayTitle),
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }

            // Summary box if present
            if (artifact.summary.isNotBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = artifact.summary,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(8.dp)
                    )
                }
            }
        }
    }
}

private fun isImageArtifact(artifact: ArtifactSnapshot): Boolean {
    if (artifact.isImage || artifact.mimeType?.startsWith("image/") == true) return true
    val str = "${artifact.name} ${artifact.absoluteUri}".lowercase()
    return str.endsWith(".png") || str.endsWith(".jpg") || str.endsWith(".jpeg") ||
            str.endsWith(".webp") || str.endsWith(".gif") || str.endsWith(".bmp") ||
            str.contains(".png?") || str.contains(".jpg?") || str.contains(".jpeg?")
}
