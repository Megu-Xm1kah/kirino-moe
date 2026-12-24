package ai.antigem.ui.onboarding

import ai.antigem.data.preferences.TerminalLauncherManager
import ai.antigem.data.updater.AppUpdateInfo
import ai.antigem.domain.model.AgentKind
import ai.antigem.i18n.L
import ai.antigem.i18n.LanguageManager
import ai.antigem.i18n.LanguageRepo
import ai.antigem.theme.LocalWindowColors
import ai.antigem.theme.ChatWallpaper
import ai.antigem.theme.AppTheme
import ai.antigem.theme.ThemeManager
import ai.antigem.theme.themeCardWallpaper
import ai.antigem.theme.isAppInDarkTheme
import ai.antigem.theme.themeHasWallpaper
import ai.antigem.ui.agents.AgentMark
import ai.antigem.ui.agents.AgentSelector
import ai.antigem.ui.components.AppPermissionsCard
import ai.antigem.ui.components.label
import ai.antigem.ui.components.rememberAppPermissionsState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ------------------------------------------------------------------ welcome

/**
 * The first page: what AntiGem is, the language button (top corner; opens [onOpenLanguage]), a suggestion to use the
 * phone's own language when the community has translated the app into it, and a newer app version when there is one.
 */
@Composable
internal fun WelcomeStep(updateInfo: AppUpdateInfo?, onOpenUpdate: () -> Unit, onOpenLanguage: () -> Unit, onNext: () -> Unit) {
    val windowColors = LocalWindowColors.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { runCatching { LanguageManager.refreshList() } } }
    val currentLabel = LanguageManager.languages.firstOrNull { it.id == LanguageManager.currentId }?.label ?: "English"

    // the phone speaks another language: is the app translated into it? (only then is the list fetched)
    val phoneLanguage = remember { java.util.Locale.getDefault().language.lowercase() }
    LaunchedEffect(phoneLanguage) {
        if (phoneLanguage.isNotEmpty() && phoneLanguage != LanguageManager.ENGLISH) LanguageRepo.refresh(maxAgeMs = 10 * 60_000L)
    }
    val suggestion = if (phoneLanguage.isEmpty() || phoneLanguage == LanguageManager.ENGLISH || LanguageManager.currentId != LanguageManager.ENGLISH) null
    else LanguageRepo.packs.filter { it.code.substringBefore('-').substringBefore('_').lowercase() == phoneLanguage }.maxByOrNull { it.percent }
    var switching by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        // the language button, in the top corner
        Row(Modifier.widthIn(max = SetupMaxWidth).fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.End) {
            Surface(
                onClick = onOpenLanguage,
                shape = RoundedCornerShape(50),
                color = windowColors.card,
                border = BorderStroke(1.dp, windowColors.border.copy(alpha = 0.6f)),
                modifier = Modifier.semantics { contentDescription = "${L.common.language}: $currentLabel" }.staggerIn(6)
            ) {
                Row(Modifier.padding(start = 12.dp, end = 8.dp, top = 7.dp, bottom = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Translate, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(currentLabel, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = windowColors.onBackground, maxLines = 1)
                    Icon(Icons.Default.ExpandMore, contentDescription = null, tint = windowColors.textSecondary, modifier = Modifier.size(18.dp))
                }
            }
        }
        Column(
            Modifier.weight(1f).widthIn(max = SetupMaxWidth).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(18.dp))
            WelcomeLogo()
            Spacer(Modifier.height(22.dp))
            Text(
                L.onboarding.steps.welcomeTitle,
                fontSize = 28.sp,
                lineHeight = 34.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() }.staggerIn(0)
            )
            Spacer(Modifier.height(8.dp))
            Text(
                L.onboarding.steps.welcomeSubtitle,
                fontSize = 15.sp,
                lineHeight = 21.sp,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.68f),
                modifier = Modifier.padding(horizontal = 6.dp).staggerIn(1)
            )
            Spacer(Modifier.height(24.dp))
            SetupCard(Modifier.staggerIn(2)) {
                FeatureRow(Icons.Outlined.SmartToy, L.onboarding.steps.featureAgentsTitle, L.onboarding.steps.featureAgentsText)
                Spacer(Modifier.height(14.dp))
                FeatureRow(Icons.Outlined.Terminal, L.onboarding.steps.featureLinuxTitle, L.onboarding.steps.featureLinuxText)
                Spacer(Modifier.height(14.dp))
                FeatureRow(Icons.Outlined.Tune, L.onboarding.steps.featureChoiceTitle, L.onboarding.steps.featureChoiceText)
            }
            AnimatedVisibility(visible = suggestion != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                val pack = suggestion
                if (pack != null) {
                    SetupCard(Modifier.padding(top = 12.dp), tint = MaterialTheme.colorScheme.primary) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RowIcon(Icons.Outlined.Translate)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(L.onboarding.steps.languageSuggest(pack.label), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = windowColors.onBackground)
                                Text(L.onboarding.steps.languageSuggestPercent(pack.percent), fontSize = 12.sp, color = windowColors.textSecondary)
                            }
                            Spacer(Modifier.width(8.dp))
                            if (switching) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            else TextButton(onClick = {
                                switching = true
                                scope.launch { useLanguagePack(pack); switching = false }
                            }) { Text(L.onboarding.steps.useLanguage, fontWeight = FontWeight.SemiBold) }
                        }
                    }
                }
            }
            if (updateInfo != null) {
                SetupCard(Modifier.padding(top = 12.dp).staggerIn(3), tint = windowColors.info) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RowIcon(Icons.Outlined.SystemUpdate, windowColors.info)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(L.onboarding.steps.updateAvailable(updateInfo.versionName), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = windowColors.onBackground)
                            Text(L.onboarding.steps.updateFirst, fontSize = 12.sp, color = windowColors.textSecondary)
                        }
                        Spacer(Modifier.width(8.dp))
                        TextButton(onClick = onOpenUpdate) { Text(L.common.update, fontWeight = FontWeight.SemiBold) }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                L.onboarding.steps.setupTakesMinutes,
                fontSize = 12.sp,
                color = windowColors.textSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.staggerIn(4)
            )
            Spacer(Modifier.height(20.dp))
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f))
        Column(Modifier.widthIn(max = SetupMaxWidth).fillMaxWidth().padding(horizontal = 22.dp, vertical = 12.dp)) {
            SetupPrimaryButton(L.settings.fullScreenLocalToolsInstaller.getStarted, onNext, icon = Icons.AutoMirrored.Filled.ArrowForward)
        }
    }
}

/** The app icon on a soft glow that breathes, floating gently; it springs in when the page opens. */
@Composable
private fun WelcomeLogo() {
    val float = rememberInfiniteTransition(label = "logoFloat")
    val dy by float.animateFloat(0f, 1f, infiniteRepeatable(tween(2600, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "logoDy")
    val glow by float.animateFloat(0.22f, 0.38f, infiniteRepeatable(tween(2600, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "logoGlow")
    val shift = with(LocalDensity.current) { 6.dp.toPx() }
    val primary = MaterialTheme.colorScheme.primary
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(170.dp)) {
        Box(Modifier.size(170.dp).background(Brush.radialGradient(listOf(primary.copy(alpha = glow), Color.Transparent)), CircleShape))
        HeroCircle(tint = Color.Transparent, size = 112) {
            ai.antigem.ui.components.AppIconImage(
                contentDescription = null,
                modifier = Modifier
                    .size(104.dp)
                    .graphicsLayer { translationY = -dy * shift }
                    .clip(RoundedCornerShape(30.dp))
            )
        }
    }
}

@Composable
private fun FeatureRow(icon: ImageVector, title: String, text: String) {
    val windowColors = LocalWindowColors.current
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.semantics(mergeDescendants = true) { }) {
        RowIcon(icon, size = 40)
        Spacer(Modifier.width(14.dp))
        Column {
            Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, color = windowColors.onBackground)
            Text(text, fontSize = 12.5.sp, lineHeight = 17.sp, color = windowColors.textSecondary)
        }
    }
}

// ------------------------------------------------------------------ permissions

/** Step 1: notifications (needed: the agents keep working in the background), files and microphone (optional). */
@Composable
internal fun PermissionsStep(onNext: () -> Unit) {
    val windowColors = LocalWindowColors.current
    val state = rememberAppPermissionsState()
    SetupPage(
        icon = Icons.Outlined.NotificationsActive,
        title = L.onboarding.steps.permsTitle,
        subtitle = L.onboarding.steps.permsSubtitle,
        bottom = {
            // one button: asks for notifications first, then goes on
            SetupPrimaryButton(
                text = if (state.notification) L.common.continueText else L.onboarding.steps.allowNotifications,
                onClick = { if (state.notification) onNext() else state.requestNotification() },
                icon = if (state.notification) Icons.AutoMirrored.Filled.ArrowForward else Icons.Outlined.NotificationsActive
            )
        }
    ) {
        AppPermissionsCard(state, Modifier.staggerIn(2))
        Spacer(Modifier.height(12.dp))
        Text(
            L.components.appPermissions.youCanChangeTheseAnytimeIn,
            fontSize = 12.sp,
            color = windowColors.textSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.staggerIn(3)
        )
    }
}

// ------------------------------------------------------------------ agents

/** Step 3: which agents the app runs (the same cards as Settings → Agents). Applied when the setup finishes. */
@Composable
internal fun AgentsStep(selected: Set<AgentKind>, onSelect: (Set<AgentKind>) -> Unit, waitingForPlace: Boolean, onNext: () -> Unit) {
    val windowColors = LocalWindowColors.current
    SetupPage(
        icon = null,
        hero = {
            HeroCircle(MaterialTheme.colorScheme.primary) {
                // one mark per agent, two by two
                Box(Modifier.size(52.dp)) {
                    val corners = listOf(Alignment.TopStart, Alignment.TopEnd, Alignment.BottomStart, Alignment.BottomEnd)
                    AgentKind.entries.take(corners.size).forEachIndexed { i, agent ->
                        AgentMark(agent, size = 28.dp, modifier = Modifier.align(corners[i]))
                    }
                }
            }
        },
        title = L.agents.setupUi.chooseYourAgents,
        subtitle = L.agents.setupUi.tickTheCodingAgentsYouWant,
        bottom = {
            SetupPrimaryButton(
                text = when (selected.size) {
                    0 -> L.agents.setupUi.pickAtLeastOneAgent
                    1 -> L.agents.setupUi.continueWithValue(selected.first().label())
                    else -> L.agents.setupUi.continueWithSelectedcountAgents(selected.size)
                },
                enabled = selected.isNotEmpty(),
                onClick = onNext
            )
        }
    ) {
        AgentSelector(selected, onSelect, modifier = Modifier.staggerIn(2), allowEmpty = true)
        if (waitingForPlace) {
            Spacer(Modifier.height(12.dp))
            Text(L.onboarding.steps.agentsLater, fontSize = 12.sp, lineHeight = 17.sp, color = windowColors.textSecondary, textAlign = TextAlign.Center)
        }
    }
}

// ------------------------------------------------------------------ look

/**
 * Step 4: light / dark / auto, the theme (with the wallpaper ones; tapping one recolors the whole app at once),
 * and the separate Terminal icon.
 */
// ------------------------------------------------------------------ safety (already done)

// ------------------------------------------------------------------ done

/**
 * The last page: a check drawn in, one burst of confetti, a short vibration, and what was set up, row by row. The
 * only place that says "You're all set". [onFinish] opens the app.
 */
@Composable
internal fun DoneStep(
    linux: FirstSetup.Linux?,
    agents: Set<AgentKind>,
    finishing: Boolean,
    onFinish: () -> Unit
) {
    val windowColors = LocalWindowColors.current
    val view = LocalView.current
    LaunchedEffect(Unit) {
        delay(620)
        confirmHaptic(view)
    }
    Box(Modifier.fillMaxSize()) {
        SetupPage(
            icon = null,
            tint = windowColors.success,
            hero = { AnimatedCheckMark(size = 120.dp, color = windowColors.success) },
            title = L.settings.fullScreenLocalToolsInstaller.youreAllSet,
            subtitle = L.onboarding.steps.doneSubtitle,
            bottom = {
                SetupPrimaryButton(
                    text = L.onboarding.steps.startUsing,
                    enabled = !finishing,
                    icon = Icons.AutoMirrored.Filled.ArrowForward,
                    color = windowColors.success,
                    contentColor = Color.White,
                    onClick = onFinish
                )
            }
        ) {
            SetupCard(Modifier.staggerIn(2)) {
                val rows = buildList {
                    add(
                        Triple(
                            L.onboarding.steps.sumLinux,
                            when (linux) {
                                FirstSetup.Linux.INSTALLED -> L.onboarding.steps.sumLinuxInstalled
                                FirstSetup.Linux.CHROOT -> L.common.ubuntuChroot
                                FirstSetup.Linux.SKIPPED, null -> L.onboarding.steps.sumLinuxSkipped
                            },
                            linux == FirstSetup.Linux.INSTALLED || linux == FirstSetup.Linux.CHROOT
                        )
                    )
                    add(Triple(L.settings.dialog.agents, agents.joinToString(", ") { it.label() }, true))
                }
                rows.forEachIndexed { i, (label, value, ok) ->
                    if (i > 0) HorizontalDivider(Modifier.padding(vertical = 2.dp), color = windowColors.border.copy(alpha = 0.4f))
                    SummaryRow(label, value, ok, Modifier.staggerIn(3 + i))
                }
            }
        }
        ConfettiBurst()
    }
}

/** One line of the summary: a check (or "!" for something left to do), what, and what was picked. */
@Composable
private fun SummaryRow(label: String, value: String, ok: Boolean, modifier: Modifier = Modifier) {
    val windowColors = LocalWindowColors.current
    val tint = if (ok) windowColors.success else windowColors.warning
    Row(modifier.fillMaxWidth().padding(vertical = 8.dp).semantics(mergeDescendants = true) { }, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(24.dp).clip(CircleShape).background(tint.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
            if (ok) Icon(Icons.Default.Check, contentDescription = null, tint = tint, modifier = Modifier.size(15.dp))
            else Text("!", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = tint)
        }
        Spacer(Modifier.width(12.dp))
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = windowColors.onBackground, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        Text(
            value,
            fontSize = 13.sp,
            color = windowColors.textSecondary,
            textAlign = TextAlign.End,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 200.dp)
        )
    }
}
