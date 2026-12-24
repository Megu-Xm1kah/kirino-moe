package ai.antigem.ui.components

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import ai.antigem.theme.*
import ai.antigem.i18n.L

object PermissionUtils {

    fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }
    }

    fun hasStoragePermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun hasAudioPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }
}

/**
 * The three permissions the app asks for (notifications are needed, files and the microphone can wait), read again
 * when the user comes back from Android's settings. [rememberAppPermissionsState] wires the system requests.
 */
class AppPermissionsState internal constructor(notification: Boolean, storage: Boolean, audio: Boolean) {
    var notification by mutableStateOf(notification)
        internal set
    var storage by mutableStateOf(storage)
        internal set
    var audio by mutableStateOf(audio)
        internal set
    internal var requestNotification: () -> Unit = {}
    internal var requestStorage: () -> Unit = {}
    internal var requestAudio: () -> Unit = {}

    val allowedCount: Int get() = listOf(notification, storage, audio).count { it }
}

@Composable
fun rememberAppPermissionsState(): AppPermissionsState {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val state = remember {
        AppPermissionsState(
            PermissionUtils.hasNotificationPermission(context),
            PermissionUtils.hasStoragePermission(context),
            PermissionUtils.hasAudioPermission(context)
        )
    }

    // Re-check permissions when returning from system settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                state.notification = PermissionUtils.hasNotificationPermission(context)
                state.storage = PermissionUtils.hasStoragePermission(context)
                state.audio = PermissionUtils.hasAudioPermission(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Permission launchers
    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        state.notification = granted || PermissionUtils.hasNotificationPermission(context)
        if (!granted && !PermissionUtils.hasNotificationPermission(context)) {
            try {
                val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            } catch (_: Exception) {
                try {
                    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.parse("package:${context.packageName}")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                } catch (_: Exception) {}
            }
        }
    }

    val audioLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        state.audio = granted || PermissionUtils.hasAudioPermission(context)
    }

    val storageLegacyLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        state.storage = PermissionUtils.hasStoragePermission(context)
    }

    state.requestNotification = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            state.notification = PermissionUtils.hasNotificationPermission(context)
        }
    }
    state.requestAudio = { audioLauncher.launch(Manifest.permission.RECORD_AUDIO) }
    state.requestStorage = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            } catch (_: Exception) {
                try {
                    val intent = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                } catch (_: Exception) {}
            }
        } else {
            storageLegacyLauncher.launch(
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                )
            )
        }
    }
    return state
}

/** The card with the three permissions: each with its Allow button, a check once it is allowed. */
@Composable
fun AppPermissionsCard(state: AppPermissionsState, modifier: Modifier = Modifier) {
    val isDark = isAppInDarkTheme() || isSystemInDarkTheme()
    val windowColors = LocalWindowColors.current
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = windowColors.card,
        border = BorderStroke(1.dp, windowColors.border.copy(alpha = if (isDark) 0.35f else 0.8f))
    ) {
        Column {
            PermissionRow(
                icon = Icons.Outlined.NotificationsActive,
                accent = windowColors.primary,
                title = L.components.appPermissions.notifications,
                subtitle = L.components.appPermissions.keepsTheBackgroundServiceRunningAnd,
                required = true,
                isGranted = state.notification,
                onAllow = { state.requestNotification() }
            )
            HorizontalDivider(
                modifier = Modifier.padding(start = 68.dp),
                color = windowColors.border.copy(alpha = if (isDark) 0.25f else 0.6f)
            )
            PermissionRow(
                icon = Icons.Outlined.Folder,
                accent = windowColors.info,
                title = L.common.files,
                subtitle = L.components.appPermissions.openProjectsAndFilesOnYour,
                required = false,
                isGranted = state.storage,
                onAllow = { state.requestStorage() }
            )
            HorizontalDivider(
                modifier = Modifier.padding(start = 68.dp),
                color = windowColors.border.copy(alpha = if (isDark) 0.25f else 0.6f)
            )
            PermissionRow(
                icon = Icons.Outlined.Mic,
                accent = windowColors.accentAlt,
                title = L.components.appPermissions.microphone,
                subtitle = L.components.appPermissions.dictateMessagesAndVoiceNotes,
                required = false,
                isGranted = state.audio,
                onAllow = { state.requestAudio() }
            )
        }
    }
}

/**
 * Notifications were turned off after the first setup: asked again, full screen, before the app opens (the first
 * setup asks for them on its own step).
 */
@Composable
fun AppPermissionsDialog(
    onDismissOrCompleted: () -> Unit
) {
    val windowColors = LocalWindowColors.current
    val state = rememberAppPermissionsState()
    val hasNotification = state.notification

    BackHandler(enabled = hasNotification) {
        onDismissOrCompleted()
    }

    val textPrimary = windowColors.onBackground
    val textSecondary = windowColors.textSecondary
    val allowedCount = state.allowedCount
    val progress by animateFloatAsState(allowedCount / 3f, label = "permProgress")

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = windowColors.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(modifier = Modifier.height(48.dp))

                // app mark
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(
                            Brush.linearGradient(
                                listOf(windowColors.primary, windowColors.primary.copy(alpha = 0.65f))
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Shield,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(34.dp)
                    )
                }

                Spacer(modifier = Modifier.height(24.dp))

                Text(
                    text = L.components.appPermissions.welcomeToAntigem,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    color = textPrimary,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = L.components.appPermissions.allowAFewThingsSoAntigem,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    color = textSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 12.dp)
                )

                Spacer(modifier = Modifier.height(32.dp))

                // progress
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = L.common.permissions,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = textPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = L.components.appPermissions.allowedcountOf3Allowed(allowedCount),
                        fontSize = 12.5.sp,
                        color = textSecondary
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp)),
                    color = windowColors.success,
                    trackColor = windowColors.fill,
                    drawStopIndicator = {}
                )

                Spacer(modifier = Modifier.height(16.dp))

                AppPermissionsCard(state)

                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = L.components.appPermissions.youCanChangeTheseAnytimeIn,
                    fontSize = 12.sp,
                    color = textSecondary.copy(alpha = 0.8f),
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(24.dp))
            }

            // continue
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                AnimatedVisibility(visible = !hasNotification) {
                    Text(
                        text = L.components.appPermissions.allowNotificationsToContinue,
                        fontSize = 12.5.sp,
                        color = textSecondary,
                        modifier = Modifier.padding(bottom = 10.dp)
                    )
                }
                Button(
                    onClick = onDismissOrCompleted,
                    enabled = hasNotification,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = windowColors.primary,
                        contentColor = Color.White,
                        disabledContainerColor = windowColors.fill,
                        disabledContentColor = windowColors.textSecondary
                    )
                ) {
                    Text(text = L.common.continueText, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                }
            }
        }
    }
}

/** One permission: icon, title, a short line, and an Allow button (a check once it is allowed). */
@Composable
private fun PermissionRow(
    icon: ImageVector,
    accent: Color,
    title: String,
    subtitle: String,
    required: Boolean,
    isGranted: Boolean,
    onAllow: () -> Unit
) {
    val windowColors = LocalWindowColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val tint by animateColorAsState(if (isGranted) windowColors.success else accent, label = "permTint")
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(tint.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        }
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = windowColors.onBackground
                )
                if (required && !isGranted) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = L.common.required,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = windowColors.primary
                    )
                }
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
                color = windowColors.textSecondary
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        AnimatedContent(targetState = isGranted, label = "permState") { granted ->
            if (granted) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(windowColors.success.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = L.common.allowed,
                        tint = windowColors.success,
                        modifier = Modifier.size(18.dp)
                    )
                }
            } else {
                FilledTonalButton(
                    onClick = onAllow,
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = accent.copy(alpha = 0.14f),
                        contentColor = accent
                    ),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).height(34.dp)
                ) {
                    Text(text = L.common.allow, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
