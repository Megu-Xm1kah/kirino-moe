package ai.antigem.ui.onboarding

import ai.antigem.theme.LocalWindowColors
import ai.antigem.data.local.BootstrapSource
import ai.antigem.data.local.LocalEnvironmentManager
import ai.antigem.data.local.LocalInstallerState
import ai.antigem.data.local.RootfsMirror
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.i18n.L
import ai.antigem.ui.components.AppToastHelper
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.ui.components.LocalTalkBackOn
import ai.antigem.ui.components.a11yMinTouchTarget

/** What the Linux page shows now. */
private enum class LinuxPhase { UNSUPPORTED, PICK, FINDING, CONFIRM, INSTALLING, DONE, ERROR }

/** The way to install picked on the Linux page. */
private enum class SourceKind { FULL, MINIMAL, ZIP }

private fun LocalInstallerState.isInstalling() =
    this is LocalInstallerState.Downloading || this is LocalInstallerState.Extracting ||
        this is LocalInstallerState.Configuring || this is LocalInstallerState.Verifying

/**
 * The setup's Linux step: how to install AntiGem's Linux (the full environment from GitHub or Hugging Face, a minimal
 * base, a ZIP file, or the Ubuntu chroot on rooted phones), its progress, and the result.
 *
 * Skipping is only offered before the install starts (and after it failed): while it installs the page has no buttons
 * at all, and Back only says to wait. It ends with a clear "installed" page (every step ticked) and a Next button.
 * A 32-bit phone gets its own page instead (nothing can be installed there).
 *
 * [standalone]: shown on its own after the setup (someone who installed nothing yet), so the last button opens the
 * app instead of naming the next step.
 */
@Composable
internal fun LinuxSetupStep(
    authPreferences: AuthPreferences,
    standalone: Boolean,
    onDone: (FirstSetup.Linux) -> Unit,
    onSkip: () -> Unit,
    onInstallingChange: (Boolean) -> Unit = {}
) {
    val windowColors = LocalWindowColors.current
    val context = LocalContext.current
    val view = LocalView.current
    val installerState by LocalEnvironmentManager.installerState.collectAsState()
    val installerLogs by LocalEnvironmentManager.installerLogs.collectAsState()
    val unsupported = remember { LocalEnvironmentManager.isUnsupported32BitDevice() }

    // ready before this page opened (the setup was left after installing) or the Ubuntu chroot was just set up
    var readyAs by rememberSaveable {
        mutableStateOf(
            if (!unsupported && LocalEnvironmentManager.isInstalled(context)) {
                if (authPreferences.isChrootModeSync()) FirstSetup.Linux.CHROOT else FirstSetup.Linux.INSTALLED
            } else null
        )
    }
    val installing = installerState.isInstalling()
    LaunchedEffect(installing) { onInstallingChange(installing) }

    // the screen stays on while installing
    val activity = (context as? android.app.Activity) ?: ((context as? android.content.ContextWrapper)?.baseContext as? android.app.Activity)
    DisposableEffect(installing) {
        val window = activity?.window
        if (installing) window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    // nothing can stop or leave an install halfway: Back only says so
    BackHandler(enabled = installing) {
        AppToastHelper.showToast(L.onboarding.linuxSetup.installingWait)
    }

    var source by rememberSaveable { mutableStateOf(SourceKind.FULL) }
    var zipUri by rememberSaveable { mutableStateOf<String?>(null) }
    var mirror by rememberSaveable { mutableStateOf(RootfsMirror.GITHUB) }
    // the site of the last full download started here (null: the last install was something else)
    var lastMirror by rememberSaveable { mutableStateOf<RootfsMirror?>(null) }
    var showChrootSetup by remember { mutableStateOf(false) }

    val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            zipUri = uri.toString()
            source = SourceKind.ZIP
        }
    }

    fun installFull() {
        lastMirror = mirror
        LocalEnvironmentManager.launchInstall(context, authPreferences, BootstrapSource.Auto(mirror))
    }

    fun installSelected(fallbackToFull: Boolean) {
        when (source) {
            SourceKind.FULL -> installFull()
            SourceKind.MINIMAL -> {
                lastMirror = null
                LocalEnvironmentManager.launchInstall(context, authPreferences, BootstrapSource.BaseMinimum)
            }
            SourceKind.ZIP -> {
                val uri = zipUri
                when {
                    uri != null -> {
                        lastMirror = null
                        LocalEnvironmentManager.launchInstall(context, authPreferences, BootstrapSource.LocalZipUri(Uri.parse(uri)))
                    }
                    fallbackToFull -> installFull()
                    else -> zipPicker.launch("*/*")
                }
            }
        }
    }

    if (showChrootSetup) {
        ai.antigem.ui.settings.chroot.ChrootSetupDialog(
            onDismiss = { showChrootSetup = false },
            onDone = {
                showChrootSetup = false
                readyAs = FirstSetup.Linux.CHROOT
            }
        )
    }

    val state = installerState
    val phase = when {
        unsupported -> LinuxPhase.UNSUPPORTED
        readyAs != null || state is LocalInstallerState.Success -> LinuxPhase.DONE
        installing -> LinuxPhase.INSTALLING
        state is LocalInstallerState.Error -> LinuxPhase.ERROR
        state is LocalInstallerState.Discovering -> LinuxPhase.FINDING
        state is LocalInstallerState.AwaitingConfirmation -> LinuxPhase.CONFIRM
        else -> LinuxPhase.PICK
    }
    // a short "done" buzz the moment the install finishes
    OnBecameTrue(phase == LinuxPhase.DONE) { confirmHaptic(view) }

    AnimatedContent(
        targetState = phase,
        transitionSpec = {
            (fadeIn(tween(320, delayMillis = 80)) + scaleIn(initialScale = 0.97f, animationSpec = tween(360, easing = EnterEasing))) togetherWith
                (fadeOut(tween(160)) + scaleOut(targetScale = 1.02f, animationSpec = tween(200)))
        },
        label = "linuxPhase"
    ) { shown ->
        when (shown) {
            LinuxPhase.UNSUPPORTED -> UnsupportedPage(onSkip = onSkip)

            LinuxPhase.PICK -> SetupPage(
                icon = Icons.Outlined.Terminal,
                title = L.settings.fullScreenLocalToolsInstaller.setUpYourLinuxEnvironment,
                subtitle = L.settings.fullScreenLocalToolsInstaller.antigemRunsItsTerminalIdeAnd,
                bottom = {
                    SetupPrimaryButton(
                        text = when (source) {
                            SourceKind.FULL -> L.onboarding.linuxSetup.installSize(LocalEnvironmentManager.ROOTFS_SIZE_LABEL)
                            SourceKind.MINIMAL -> L.settings.fullScreenLocalToolsInstaller.installMinimal33Mb
                            SourceKind.ZIP -> if (zipUri != null) L.settings.fullScreenLocalToolsInstaller.installFromZip
                            else L.settings.fullScreenLocalToolsInstaller.chooseAZipFile
                        },
                        icon = Icons.Default.Download,
                        onClick = { installSelected(fallbackToFull = false) }
                    )
                    SetupTextButton(L.settings.fullScreenLocalToolsInstaller.skipForNow, onSkip)
                }
            ) {
                SourcePicker(
                    selected = source,
                    zipName = zipUri?.substringAfterLast('/'),
                    mirror = mirror,
                    onSelectMirror = { mirror = it },
                    onSelect = { source = it },
                    onPickZip = { zipPicker.launch("*/*") },
                    onOpenChroot = { showChrootSetup = true }
                )
                Spacer(Modifier.height(16.dp))
                DeviceInfoLine()
            }

            LinuxPhase.FINDING -> SetupPage(
                icon = Icons.Outlined.CloudDownload,
                title = L.settings.fullScreenLocalToolsInstaller.findingTheLatestRelease,
                subtitle = L.settings.fullScreenLocalToolsInstaller.checkingForTheLatestVerifiedArchive,
                bottom = { SetupTextButton(L.common.cancel, { LocalEnvironmentManager.resetState() }) }
            ) {
                SetupCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
                        Spacer(Modifier.width(14.dp))
                        Text((state as? LocalInstallerState.Discovering)?.message.orEmpty(), fontSize = 14.sp, color = windowColors.onBackground)
                    }
                }
            }

            LinuxPhase.CONFIRM -> {
                val info = (state as? LocalInstallerState.AwaitingConfirmation)?.packageInfo
                SetupPage(
                    icon = Icons.Outlined.CloudDownload,
                    title = L.settings.fullScreenLocalToolsInstaller.readyToInstall,
                    subtitle = L.settings.fullScreenLocalToolsInstaller.reviewTheDetailsAndConfirm,
                    bottom = {
                        SetupPrimaryButton(
                            text = L.settings.fullScreenLocalToolsInstaller.confirmInstall,
                            icon = Icons.Default.Download,
                            enabled = info != null,
                            onClick = {
                                info?.let { LocalEnvironmentManager.launchInstall(context, authPreferences, BootstrapSource.DirectUrl(it.url)) }
                            }
                        )
                        SetupTextButton(L.settings.fullScreenLocalToolsInstaller.changeSource, { LocalEnvironmentManager.resetState() })
                    }
                ) {
                    if (info != null) SetupCard {
                        DetailRow(L.settings.fullScreenLocalToolsInstaller.release, info.releaseTag)
                        DetailRow(L.settings.fullScreenLocalToolsInstaller.architecture, info.arch, MaterialTheme.colorScheme.primary)
                        DetailRow(L.settings.fullScreenLocalToolsInstaller.downloadSize, info.sizeFormatted, windowColors.success)
                        HorizontalDivider(Modifier.padding(vertical = 10.dp), color = windowColors.border.copy(alpha = 0.5f))
                        Text(info.url, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = windowColors.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            // no buttons while it installs: it can't be skipped or sent to the background halfway
            LinuxPhase.INSTALLING -> SetupPage(
                icon = null,
                hero = { InstallingHero() },
                title = L.settings.fullScreenLocalToolsInstaller.installing,
                subtitle = L.onboarding.linuxSetup.installingSubtitle,
                bottom = null
            ) {
                InstallSteps(state, done = false)
                if (installerLogs.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    InstallerLog(installerLogs)
                }
            }

            LinuxPhase.DONE -> {
                val chroot = readyAs == FirstSetup.Linux.CHROOT
                SetupPage(
                    icon = null,
                    hero = { AnimatedCheckMark(size = 96.dp, color = windowColors.success) },
                    title = L.onboarding.linuxSetup.installedTitle,
                    subtitle = if (chroot) L.onboarding.linuxSetup.chrootReady else L.onboarding.linuxSetup.installedSubtitle,
                    bottom = {
                        SetupPrimaryButton(
                            text = if (standalone) L.settings.fullScreenLocalToolsInstaller.continueToAntigem else L.onboarding.linuxSetup.nextAgents,
                            icon = Icons.AutoMirrored.Filled.ArrowForward,
                            onClick = { onDone(readyAs ?: FirstSetup.Linux.INSTALLED) }
                        )
                    }
                ) {
                    if (!chroot) InstallSteps(state, done = true)
                    (state as? LocalInstallerState.Success)?.totalDiskUsageFormatted?.takeIf { it.isNotBlank() }?.let { used ->
                        Spacer(Modifier.height(12.dp))
                        Text(
                            L.onboarding.linuxSetup.usesSpace(used),
                            fontSize = 12.5.sp,
                            color = windowColors.textSecondary,
                            modifier = Modifier.staggerIn(3)
                        )
                    }
                }
            }

            LinuxPhase.ERROR -> {
                val failedMirror = lastMirror
                SetupPage(
                    icon = Icons.Outlined.ErrorOutline,
                    tint = windowColors.danger,
                    title = L.settings.fullScreenLocalToolsInstaller.setupDidntFinish,
                    subtitle = when {
                        failedMirror != null && LocalEnvironmentManager.ROOTFS_MIRRORS.size > 1 -> L.settings.fullScreenLocalToolsInstaller.tryAgainSwitchToTheOther
                        failedMirror != null -> L.settings.fullScreenLocalToolsInstaller.tryAgainOrOpenTheDownload
                        else -> L.settings.fullScreenLocalToolsInstaller.youCanTryAgainOrInstall
                    },
                    bottom = {
                        if (failedMirror != null) {
                            // the full download failed: the same site again, or the other one
                            MirrorChooser(selected = mirror, onSelect = { mirror = it })
                            Spacer(Modifier.height(10.dp))
                            SetupPrimaryButton(
                                text = if (mirror == failedMirror) L.common.tryAgain else L.settings.fullScreenLocalToolsInstaller.downloadFromLabel(mirror.label),
                                icon = if (mirror == failedMirror) Icons.Default.Refresh else Icons.Default.Download,
                                onClick = { installFull() }
                            )
                        } else {
                            SetupPrimaryButton(L.common.tryAgain, { installSelected(fallbackToFull = true) }, icon = Icons.Default.Refresh)
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                            SetupTextButton(L.settings.fullScreenLocalToolsInstaller.changeSource, { LocalEnvironmentManager.resetState() }, Modifier.weight(1f))
                            SetupTextButton(L.settings.fullScreenLocalToolsInstaller.skipForNow, onSkip, Modifier.weight(1f))
                        }
                    }
                ) {
                    SetupCard(tint = windowColors.danger) {
                        Text(
                            (state as? LocalInstallerState.Error)?.errorMessage.orEmpty(),
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            color = windowColors.onBackground,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                        )
                    }
                    if (installerLogs.isNotEmpty()) {
                        Spacer(Modifier.height(14.dp))
                        InstallerLog(installerLogs)
                    }
                }
            }
        }
    }
}

/** 32-bit phone: nothing can be installed here. */
@Composable
private fun UnsupportedPage(onSkip: () -> Unit) {
    val windowColors = LocalWindowColors.current
    val abis = remember { android.os.Build.SUPPORTED_ABIS?.joinToString(", ").orEmpty() }
    SetupPage(
        icon = Icons.Outlined.Memory,
        tint = windowColors.warning,
        title = L.onboarding.linuxSetup.unsupportedTitle,
        subtitle = L.onboarding.linuxSetup.unsupportedText,
        bottom = {
            SetupTextButton(L.settings.fullScreenLocalToolsInstaller.skipForNow, onSkip)
        }
    ) {
        SetupCard(Modifier.staggerIn(2)) {
            Text(L.settings.fullScreenLocalToolsInstaller.youCanStillUseAntigem, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = windowColors.onBackground)
            Spacer(Modifier.height(10.dp))
            listOf(
                Icons.Outlined.Dns to L.onboarding.linuxSetup.unsupportedServer,
                Icons.Outlined.Computer to L.onboarding.linuxSetup.unsupportedPc
            ).forEach { (icon, text) ->
                Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.Top) {
                    Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(text, fontSize = 13.5.sp, lineHeight = 19.sp, color = windowColors.textSecondary)
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(abis, fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = windowColors.textSecondary.copy(alpha = 0.7f), textAlign = TextAlign.Center)
    }
}

/**
 * The Linux step on its own, after the setup: for someone who has not installed the Linux environment yet (and did
 * not skip it on purpose). [onFinished] with how it ended; Back (when not installing) only hides it for now.
 */
@Composable
fun LinuxInstallScreen(authPreferences: AuthPreferences, onFinished: (FirstSetup.Linux) -> Unit, onLater: () -> Unit) {
    var installing by remember { mutableStateOf(false) }
    BackHandler(enabled = !installing) { onLater() }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(
            Modifier.fillMaxSize()
                .background(Brush.verticalGradient(listOf(MaterialTheme.colorScheme.primary.copy(alpha = 0.08f), Color.Transparent, Color.Transparent)))
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Column(Modifier.fillMaxSize()) {
                Spacer(Modifier.height(12.dp))
                LinuxSetupStep(
                    authPreferences = authPreferences,
                    standalone = true,
                    onDone = onFinished,
                    onSkip = { onFinished(FirstSetup.Linux.SKIPPED) },
                    onInstallingChange = { installing = it }
                )
            }
        }
    }
}

// ------------------------------------------------------------------ pieces

/** The install's icon with a ring turning round it. */
@Composable
private fun InstallingHero() {
    Box(Modifier.size(92.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(
            modifier = Modifier.size(92.dp).clearAndSetSemantics { },
            strokeWidth = 3.dp,
            color = MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
        )
        HeroIcon(Icons.Outlined.Terminal, MaterialTheme.colorScheme.primary, size = 72)
    }
}

@Composable
private fun SourcePicker(
    selected: SourceKind,
    zipName: String?,
    mirror: RootfsMirror,
    onSelectMirror: (RootfsMirror) -> Unit,
    onSelect: (SourceKind) -> Unit,
    onPickZip: () -> Unit,
    onOpenChroot: () -> Unit
) {
    val windowColors = LocalWindowColors.current
    // the other ways stay folded unless one of them is picked
    var others by rememberSaveable { mutableStateOf(selected != SourceKind.FULL) }
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ChoiceCard(
            icon = Icons.Outlined.CloudDownload,
            title = L.settings.fullScreenLocalToolsInstaller.fullEnvironment,
            tag = L.onboarding.linuxSetup.recommendedTag(LocalEnvironmentManager.ROOTFS_SIZE_LABEL),
            description = L.settings.fullScreenLocalToolsInstaller.verifiedRootfsWithTheToolsAnd,
            selected = selected == SourceKind.FULL,
            onClick = { onSelect(SourceKind.FULL) },
            modifier = Modifier.staggerIn(2)
        ) {
            // where it comes from: GitHub or Hugging Face (the same verified file on both)
            AnimatedVisibility(visible = selected == SourceKind.FULL) {
                Column(Modifier.padding(top = 12.dp)) { MirrorChooser(selected = mirror, onSelect = onSelectMirror) }
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .semantics { stateDescription = if (others) L.components.a11y.expanded else L.components.a11y.collapsed }
                .clickable(role = Role.Button) { others = !others }
                .padding(horizontal = 6.dp, vertical = 8.dp)
                .staggerIn(3),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                L.onboarding.linuxSetup.otherWays,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f)
            )
            Icon(if (others) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        }
        AnimatedVisibility(visible = others, enter = expandVertically(tween(280, easing = EnterEasing)) + fadeIn(), exit = shrinkVertically(tween(200)) + fadeOut()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ChoiceCard(
                    icon = Icons.Outlined.Bolt,
                    title = L.settings.fullScreenLocalToolsInstaller.minimal,
                    tag = "~33 MB",
                    description = L.settings.fullScreenLocalToolsInstaller.cleanTermuxBaseForGetbootstraparchCore(LocalEnvironmentManager.getBootstrapArch()),
                    selected = selected == SourceKind.MINIMAL,
                    onClick = { onSelect(SourceKind.MINIMAL) }
                )
                ChoiceCard(
                    icon = Icons.Outlined.Storage,
                    title = L.common.ubuntuChrootRoot,
                    tag = L.onboarding.linuxSetup.rootedTag,
                    description = L.settings.fullScreenLocalToolsInstaller.aRealUbuntuInsteadOfAntigems,
                    selected = false,
                    onClick = onOpenChroot,
                    choice = false
                )
                ChoiceCard(
                    icon = Icons.Outlined.FolderOpen,
                    title = L.settings.fullScreenLocalToolsInstaller.fromAZipFile,
                    tag = null,
                    description = L.settings.fullScreenLocalToolsInstaller.aBootstrapBackupOrCustomRootfs,
                    selected = selected == SourceKind.ZIP,
                    onClick = { onSelect(SourceKind.ZIP) }
                ) {
                    AnimatedVisibility(visible = selected == SourceKind.ZIP) {
                        Column(Modifier.padding(top = 12.dp)) {
                            OutlinedButton(onClick = onPickZip, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    if (zipName != null) L.settings.fullScreenLocalToolsInstaller.chooseAnotherFile else L.settings.fullScreenLocalToolsInstaller.chooseFile,
                                    fontSize = 13.5.sp
                                )
                            }
                            if (zipName != null) {
                                Text(
                                    zipName,
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = windowColors.success,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(top = 8.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * GitHub | Hugging Face: where the full rootfs is downloaded from (the same verified zip on both). The ↗ on each opens
 * that site's page, where the zip can be downloaded by hand and installed with "From a ZIP file".
 */
@Composable
private fun MirrorChooser(selected: RootfsMirror, onSelect: (RootfsMirror) -> Unit) {
    val windowColors = LocalWindowColors.current
    val uriHandler = LocalUriHandler.current
    val accent = MaterialTheme.colorScheme.primary
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().selectableGroup()) {
        LocalEnvironmentManager.ROOTFS_MIRRORS.forEach { m ->
            val isSelected = m == selected
            Surface(
                onClick = { onSelect(m) },
                shape = RoundedCornerShape(12.dp),
                color = if (isSelected) accent.copy(alpha = 0.12f) else windowColors.card,
                border = BorderStroke(1.dp, if (isSelected) accent else windowColors.border.copy(alpha = 0.6f)),
                modifier = Modifier.weight(1f).semantics { this.selected = isSelected; role = Role.RadioButton }
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp)) {
                    Text(
                        m.label,
                        fontSize = 13.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (isSelected) accent else windowColors.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = { runCatching { uriHandler.openUri(LocalEnvironmentManager.rootfsPage(m)) } }, modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(36.dp)) {
                        Icon(
                            Icons.Outlined.OpenInNew,
                            contentDescription = L.settings.fullScreenLocalToolsInstaller.openTheLabelDownloadPage(m.label),
                            tint = if (isSelected) accent else windowColors.textSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }
}

/** A card to pick (a radio button for TalkBack), or with [choice] false one that opens something (a button). */
@Composable
private fun ChoiceCard(
    icon: ImageVector,
    title: String,
    tag: String?,
    description: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    choice: Boolean = true,
    extra: @Composable ColumnScope.() -> Unit = {}
) {
    val windowColors = LocalWindowColors.current
    val accent = MaterialTheme.colorScheme.primary
    val borderColor by animateColorAsState(if (selected) accent else windowColors.border.copy(alpha = 0.6f), label = "choiceBorder")
    val isSelected = selected
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = if (selected) accent.copy(alpha = 0.06f) else windowColors.card,
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, borderColor),
        modifier = modifier.fillMaxWidth().semantics {
            if (choice) {
                this.selected = isSelected
                role = Role.RadioButton
            } else role = Role.Button
        }
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                RowIcon(icon, if (selected) accent else windowColors.textSecondary, size = 40)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = windowColors.onBackground)
                    if (tag != null) Text(tag, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = if (selected) accent else windowColors.textSecondary)
                    Spacer(Modifier.height(4.dp))
                    Text(description, fontSize = 12.5.sp, lineHeight = 17.sp, color = windowColors.textSecondary)
                }
                if (choice) {
                    Spacer(Modifier.width(10.dp))
                    Box(
                        Modifier.size(22.dp).clip(CircleShape)
                            .then(if (selected) Modifier.background(accent) else Modifier.border(1.5.dp, windowColors.border, CircleShape)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (selected) Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(14.dp))
                    }
                }
            }
            extra()
        }
    }
}

/** Download → Unpack → Configure → Verify: the active step shows its progress; [done] ticks all four. */
@Composable
private fun InstallSteps(state: LocalInstallerState, done: Boolean) {
    val windowColors = LocalWindowColors.current
    val active = when {
        done -> 4
        state is LocalInstallerState.Downloading -> 0
        state is LocalInstallerState.Extracting -> 1
        state is LocalInstallerState.Configuring -> 2
        state is LocalInstallerState.Verifying -> 3
        else -> 0
    }
    val titles = listOf(
        L.common.download,
        L.settings.fullScreenLocalToolsInstaller.unpackFiles,
        L.settings.fullScreenLocalToolsInstaller.configureShell,
        L.settings.fullScreenLocalToolsInstaller.verify
    )
    SetupCard(Modifier.staggerIn(2), tint = if (done) windowColors.success else null) {
        titles.forEachIndexed { i, title ->
            StepRow(index = i, title = title, done = i < active, current = i == active, last = i == titles.lastIndex) {
                when (state) {
                    is LocalInstallerState.Downloading -> {
                        StepProgress(state.progressFraction)
                        Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                            Text(
                                "${LocalEnvironmentManager.formatFileSize(state.bytesDownloaded)} / ${LocalEnvironmentManager.formatFileSize(state.totalBytes)}",
                                fontSize = 12.sp,
                                color = windowColors.textSecondary,
                                modifier = Modifier.weight(1f)
                            )
                            Text(state.speedText, fontSize = 12.sp, color = windowColors.textSecondary)
                        }
                    }
                    is LocalInstallerState.Extracting -> {
                        StepProgress(state.progressFraction)
                        StepDetail(state.currentFileName, mono = true)
                    }
                    is LocalInstallerState.Configuring -> {
                        StepProgress(state.progressFraction)
                        StepDetail(state.stepDescription)
                    }
                    is LocalInstallerState.Verifying -> StepDetail(L.settings.fullScreenLocalToolsInstaller.runningTestname(state.testName), mono = true)
                    else -> {}
                }
            }
        }
    }
}

@Composable
private fun StepRow(index: Int, title: String, done: Boolean, current: Boolean, last: Boolean, detail: @Composable ColumnScope.() -> Unit) {
    val windowColors = LocalWindowColors.current
    val accent = MaterialTheme.colorScheme.primary
    val dot by animateColorAsState(
        when {
            done -> windowColors.success
            current -> accent
            else -> windowColors.fill
        },
        tween(300),
        label = "stepDot"
    )
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            // the check / spinner / number: the step's title says its state instead
            Box(Modifier.size(26.dp).clearAndSetSemantics { }.clip(CircleShape).background(dot), contentAlignment = Alignment.Center) {
                AnimatedContent(
                    targetState = if (done) 2 else if (current) 1 else 0,
                    transitionSpec = { scaleIn(initialScale = 0.4f, animationSpec = tween(260, easing = EnterEasing)) + fadeIn() togetherWith fadeOut(tween(100)) },
                    label = "stepMark"
                ) { mark ->
                    when (mark) {
                        2 -> Icon(Icons.Default.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(15.dp))
                        1 -> CircularProgressIndicator(color = MaterialTheme.colorScheme.onPrimary, strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
                        else -> Text("${index + 1}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = windowColors.textSecondary)
                    }
                }
            }
            if (!last) {
                Box(
                    Modifier.width(2.dp).weight(1f).padding(vertical = 3.dp)
                        .background(if (done) windowColors.success.copy(alpha = 0.6f) else windowColors.border.copy(alpha = 0.6f))
                )
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f).padding(top = 3.dp, bottom = if (last) 0.dp else 18.dp)) {
            Text(
                title,
                fontSize = 14.5.sp,
                fontWeight = if (current) FontWeight.SemiBold else FontWeight.Medium,
                color = if (done || current) windowColors.onBackground else windowColors.textSecondary,
                modifier = Modifier.semantics {
                    stateDescription = when {
                        done -> L.common.done
                        current -> L.settings.fullScreenLocalToolsInstaller.stepInProgress
                        else -> L.settings.fullScreenLocalToolsInstaller.stepNotStarted
                    }
                }
            )
            if (current) {
                Spacer(Modifier.height(8.dp))
                detail()
            }
        }
    }
}

@Composable
private fun StepProgress(fraction: Float) {
    val windowColors = LocalWindowColors.current
    val animated by animateFloatAsState(fraction, animationSpec = tween(300, easing = LinearEasing), label = "stepProgress")
    Row(verticalAlignment = Alignment.CenterVertically) {
        LinearProgressIndicator(
            progress = { animated },
            modifier = Modifier.weight(1f).height(6.dp).clip(RoundedCornerShape(3.dp)),
            color = MaterialTheme.colorScheme.primary,
            trackColor = windowColors.fill,
            drawStopIndicator = {}
        )
        Spacer(Modifier.width(10.dp))
        // the bar says it
        Text("${(fraction * 100).toInt()}%", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary, modifier = Modifier.clearAndSetSemantics { })
    }
}

@Composable
private fun StepDetail(text: String, mono: Boolean = false) {
    val windowColors = LocalWindowColors.current
    Text(
        text,
        fontSize = 12.sp,
        fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
        color = windowColors.textSecondary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(top = 6.dp)
    )
}

@Composable
private fun DetailRow(label: String, value: String, valueColor: Color = Color.Unspecified) {
    val windowColors = LocalWindowColors.current
    val resolvedValueColor = if (valueColor == Color.Unspecified) windowColors.onBackground else valueColor
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).semantics(mergeDescendants = true) { }) {
        Text(label, fontSize = 13.sp, color = windowColors.textSecondary, modifier = Modifier.weight(1f))
        Text(value, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace, color = resolvedValueColor)
    }
}

/** This device's CPU facts, in one quiet line (they decide which archive fits). */
@Composable
private fun DeviceInfoLine() {
    val windowColors = LocalWindowColors.current
    val hw = remember { LocalEnvironmentManager.getDeviceHardwareInfo() }
    val va = when (hw.vaBits) {
        48 -> L.settings.fullScreenLocalToolsInstaller.n48BitAddressSpace to windowColors.success
        39 -> L.settings.fullScreenLocalToolsInstaller.n39BitAddressSpace to windowColors.warning
        else -> null
    }
    val atomics = when (hw.hasAtomics) {
        true -> L.settings.fullScreenLocalToolsInstaller.lseAtomics to windowColors.success
        false -> L.settings.fullScreenLocalToolsInstaller.noLseAtomics to windowColors.danger
        else -> null
    }
    Row(Modifier.fillMaxWidth().staggerIn(4), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.Memory, contentDescription = null, tint = windowColors.textSecondary, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(6.dp))
        Text(hw.arch, fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = windowColors.textSecondary)
        listOfNotNull(va, atomics).forEach { (label, color) ->
            Text("  ·  ", fontSize = 12.sp, color = windowColors.textSecondary, modifier = Modifier.clearAndSetSemantics { })
            Box(Modifier.size(6.dp).clip(CircleShape).background(color))
            Spacer(Modifier.width(5.dp))
            Text(label, fontSize = 12.sp, color = windowColors.textSecondary)
        }
    }
}

/** The installer's log, folded under "Show details". */
@Composable
private fun InstallerLog(lines: List<String>) {
    val windowColors = LocalWindowColors.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()
    LaunchedEffect(lines.size, expanded) {
        if (expanded && lines.isNotEmpty()) listState.animateScrollToItem(lines.size - 1)
    }
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .clip(RoundedCornerShape(10.dp))
                .semantics { stateDescription = if (expanded) L.components.a11y.expanded else L.components.a11y.collapsed }
                .clickable(role = Role.Button) { expanded = !expanded }
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                if (expanded) L.settings.fullScreenLocalToolsInstaller.hideDetails else L.settings.fullScreenLocalToolsInstaller.showDetails,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = windowColors.textSecondary
            )
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null, tint = windowColors.textSecondary, modifier = Modifier.size(18.dp))
        }
        AnimatedVisibility(visible = expanded) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .heightIn(min = 80.dp, max = 220.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(windowColors.terminalBg)
                    .padding(12.dp)
            ) {
                items(lines) { line ->
                    Text(
                        line,
                        fontSize = 10.5.sp,
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 14.sp,
                        color = when {
                            line.contains("⚠") || line.contains("Fail") || line.contains("Error") -> windowColors.danger
                            line.contains("✓") || line.contains("Success") || line.contains("ready") || line.contains("Extracted") -> windowColors.success
                            else -> windowColors.onTerminal(windowColors.editorText)
                        }
                    )
                }
            }
        }
    }
}
