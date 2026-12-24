package ai.antigem.ui.onboarding

import ai.antigem.theme.LocalWindowColors
import ai.antigem.i18n.L
import ai.antigem.i18n.LanguageManager
import ai.antigem.i18n.LanguageRepo
import ai.antigem.ui.components.AppToastHelper
import ai.antigem.ui.components.ChatToastType
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Downloads community language [pack] if it isn't on the phone yet (or has an update), then shows the app in it.
 * The same steps as Settings → Language. False (and a toast saying why) when it didn't work.
 */
internal suspend fun useLanguagePack(pack: LanguageRepo.Pack): Boolean {
    if (LanguageRepo.stateOf(pack.id) != LanguageRepo.State.INSTALLED) {
        val failed = LanguageRepo.install(pack).exceptionOrNull()
        if (failed != null) {
            AppToastHelper.showToast(ai.antigem.ui.settings.repoErrorText(failed), ChatToastType.ERROR)
            return false
        }
    }
    return useLanguage(pack.localId, pack.label)
}

/** Shows the app in the language [id] that is on the phone (it redraws at once). */
internal suspend fun useLanguage(id: String, label: String): Boolean {
    val ok = withContext(Dispatchers.IO) {
        runCatching { LanguageManager.refreshList() }
        LanguageManager.apply(id)
    }
    if (!ok) AppToastHelper.showToast(L.settings.language.couldNotLoad(label), ChatToastType.ERROR)
    return ok
}

/**
 * The welcome page's language picker: a sheet that slides up over the setup (not a separate window). The languages
 * on the phone (English is built in), then the community's translations from the antigem_languages repository (the
 * list is fetched when it opens): tapping one downloads it and the whole app switches to it right away. Optional:
 * closing it keeps English.
 */
@Composable
internal fun LanguagePickerSheet(visible: Boolean, onDismiss: () -> Unit) {
    BackHandler(enabled = visible, onBack = onDismiss)
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(visible = visible, enter = fadeIn(tween(220)), exit = fadeOut(tween(200))) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.5f))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss)
            )
        }
        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(tween(380, easing = EnterEasing)) { it } + fadeIn(tween(180)),
            exit = slideOutVertically(tween(240, easing = ExitEasing)) { it } + fadeOut(tween(200)),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            Surface(
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 4.dp,
                modifier = Modifier
                    .widthIn(max = SetupMaxWidth)
                    .fillMaxWidth()
                    .fillMaxHeight(0.86f)
                    // taps on the sheet stay on it
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            ) {
                LanguagePickerContent(onDone = onDismiss)
            }
        }
    }
}

@Composable
private fun LanguagePickerContent(onDone: () -> Unit) {
    val windowColors = LocalWindowColors.current
    val scope = rememberCoroutineScope()
    // the language (or pack) being switched to / downloaded now
    var busy by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { runCatching { LanguageManager.refreshList() } }
        LanguageRepo.refresh(maxAgeMs = 2 * 60_000L)
    }
    val current = LanguageManager.currentId
    val q = query.trim()
    fun matches(vararg texts: String) = q.isEmpty() || texts.any { it.contains(q, ignoreCase = true) }
    val onPhone = LanguageManager.languages.filter { matches(it.label, it.name, it.nativeName, it.code) }
    // the community's packs that are not on the phone yet (the downloaded ones are in the list above)
    val packs = LanguageRepo.packs
        .filter { LanguageRepo.stateOf(it.id) == LanguageRepo.State.AVAILABLE }
        .filter { matches(it.label, it.name, it.nativeName, it.code) }
        .sortedByDescending { it.percent }

    fun use(id: String, label: String) {
        if (busy != null) return
        if (id == current) { onDone(); return }
        busy = id
        scope.launch {
            val ok = useLanguage(id, label)
            busy = null
            if (ok) { delay(250); onDone() }
        }
    }

    fun download(pack: LanguageRepo.Pack) {
        if (busy != null) return
        busy = pack.localId
        scope.launch {
            val ok = useLanguagePack(pack)
            busy = null
            if (ok) { delay(250); onDone() }
        }
    }

    Column(Modifier.fillMaxSize().navigationBarsPadding().imePadding()) {
        Column(Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, top = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.width(36.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f)))
            Spacer(Modifier.height(16.dp))
            HeroIcon(Icons.Outlined.Translate, MaterialTheme.colorScheme.primary, size = 56)
            Spacer(Modifier.height(10.dp))
            Text(
                L.onboarding.languagePicker.title,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() }
            )
            Spacer(Modifier.height(6.dp))
            Text(
                L.onboarding.languagePicker.subtitle,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            if (LanguageManager.languages.size + LanguageRepo.packs.size > 8) {
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = { Text(L.common.search) },
                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Spacer(Modifier.height(8.dp))
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            item { SetupSectionTitle(L.onboarding.languagePicker.onThisPhone, Modifier.padding(horizontal = 6.dp)) }
            items(onPhone, key = { "on:" + it.id }) { info ->
                val percent = if (info.total <= 0) 100 else (info.translated * 100L / info.total).toInt()
                LanguageRow(
                    title = info.label,
                    subtitle = if (info.id == LanguageManager.ENGLISH) L.onboarding.languagePicker.builtIn
                    else L.onboarding.languagePicker.percentTranslated(percent),
                    selected = info.id == current,
                    busy = busy == info.id,
                    download = false,
                    onClick = { use(info.id, info.label) }
                )
            }
            item { SetupSectionTitle(L.onboarding.languagePicker.community, Modifier.padding(start = 6.dp, end = 6.dp, top = 10.dp)) }
            when {
                packs.isEmpty() && LanguageRepo.loading -> item {
                    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(L.onboarding.languagePicker.loadingList, fontSize = 13.5.sp, color = windowColors.textSecondary)
                    }
                }
                packs.isEmpty() && LanguageRepo.error != null && LanguageRepo.packs.isEmpty() -> item {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 8.dp)) {
                        Text(ai.antigem.ui.settings.repoErrorText(LanguageRepo.error), fontSize = 13.sp, lineHeight = 18.sp, color = windowColors.textSecondary)
                        TextButton(onClick = { scope.launch { LanguageRepo.refresh() } }) { Text(L.common.retry) }
                    }
                }
                packs.isEmpty() -> item {
                    Text(
                        if (q.isNotEmpty()) L.onboarding.languagePicker.noMatches else L.onboarding.languagePicker.allOnPhone,
                        fontSize = 13.sp,
                        color = windowColors.textSecondary,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp)
                    )
                }
                else -> items(packs, key = { "repo:" + it.id }) { pack ->
                    LanguageRow(
                        title = pack.label,
                        subtitle = listOfNotNull(
                            L.onboarding.languagePicker.percentTranslated(pack.percent),
                            ai.antigem.ui.settings.byLine(pack.authors)
                        ).joinToString(" · "),
                        selected = false,
                        busy = busy == pack.localId || pack.id in LanguageRepo.downloading,
                        download = true,
                        onClick = { download(pack) }
                    )
                }
            }
        }
    }
}

@Composable
private fun LanguageRow(title: String, subtitle: String, selected: Boolean, busy: Boolean, download: Boolean, onClick: () -> Unit) {
    val windowColors = LocalWindowColors.current
    val accent = MaterialTheme.colorScheme.primary
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = if (selected) accent.copy(alpha = 0.08f) else windowColors.card,
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, if (selected) accent else windowColors.border.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth().semantics {
            role = Role.RadioButton
            stateDescription = if (selected) L.common.inUse else ""
        }
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = windowColors.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, fontSize = 12.sp, color = windowColors.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(10.dp))
            Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) {
                when {
                    busy -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    selected -> Box(Modifier.size(24.dp).clip(CircleShape).background(accent), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(15.dp))
                    }
                    download -> Icon(Icons.Outlined.CloudDownload, contentDescription = null, tint = accent, modifier = Modifier.size(22.dp))
                }
            }
        }
    }
}
