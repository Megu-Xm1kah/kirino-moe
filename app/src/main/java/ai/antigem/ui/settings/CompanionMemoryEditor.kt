package ai.antigem.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.companion.profile.CompanionMemoryCategory
import ai.antigem.companion.profile.CompanionProfiles
import ai.antigem.companion.profile.CompanionStore
import ai.antigem.companion.profile.DEFAULT_EPISODE_PAGE_SIZE
import ai.antigem.i18n.L
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.LocalDate

private enum class NoteFailure { READ, SAVE, FORGET }

private enum class EpisodeFailure { LIST, READ, SAVE, FORGET }

/**
 * Memory note editor shown inside [CompanionProfileDialog].
 *
 * Nothing is read automatically: each markdown note is read only after its “Read notes” button is tapped, and the
 * dated episodes list is loaded only after “Load episodes” is tapped (dates are paged newest first and an episode's
 * text is read only when its date is tapped). All state is held in plain [remember], never saved state.
 *
 * The profile's privacy switches are owned by the dialog; this editor only shows whether a category is currently
 * excluded from context and never changes the config.
 */
@Composable
internal fun CompanionMemoryEditor(
    store: CompanionStore,
    disabledCategories: Set<CompanionMemoryCategory>
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column {
            Text(
                L.settings.companionProfile.memoryNotesTitle,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                L.settings.companionProfile.memoryNotesHint,
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
            )
        }

        MarkdownMemorySection(
            store = store,
            category = CompanionMemoryCategory.PREFERENCES,
            title = L.settings.companionProfile.memoryPreferences,
            excludedFromContext = CompanionMemoryCategory.PREFERENCES in disabledCategories
        )
        MarkdownMemorySection(
            store = store,
            category = CompanionMemoryCategory.RELATIONSHIPS,
            title = L.settings.companionProfile.memoryRelationships,
            excludedFromContext = CompanionMemoryCategory.RELATIONSHIPS in disabledCategories
        )
        MarkdownMemorySection(
            store = store,
            category = CompanionMemoryCategory.ONGOING,
            title = L.settings.companionProfile.memoryOngoing,
            excludedFromContext = CompanionMemoryCategory.ONGOING in disabledCategories
        )
        EpisodesMemorySection(
            store = store,
            excludedFromContext = CompanionMemoryCategory.EPISODES in disabledCategories
        )
    }
}

@Composable
private fun MarkdownMemorySection(
    store: CompanionStore,
    category: CompanionMemoryCategory,
    title: String,
    excludedFromContext: Boolean
) {
    val scope = rememberCoroutineScope()
    var loaded by remember(category) { mutableStateOf(false) }
    var original by remember(category) { mutableStateOf("") }
    var text by remember(category) { mutableStateOf("") }
    var busy by remember(category) { mutableStateOf(false) }
    var saved by remember(category) { mutableStateOf(false) }
    var forgotten by remember(category) { mutableStateOf(false) }
    var failure by remember(category) { mutableStateOf<NoteFailure?>(null) }
    var confirmForget by remember(category) { mutableStateOf(false) }
    val dirty = loaded && text != original

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        title,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (excludedFromContext) {
                        Text(
                            L.settings.companionProfile.excluded,
                            fontSize = 10.5.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        )
                    }
                }
                if (!loaded) {
                    OutlinedButton(
                        onClick = {
                            if (busy) return@OutlinedButton
                            busy = true
                            saved = false
                            forgotten = false
                            failure = null
                            scope.launch {
                                try {
                                    val content = store.readMemoryCategory(CompanionProfiles.DEFAULT_ID, category).orEmpty()
                                    original = content
                                    text = content
                                    loaded = true
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    failure = NoteFailure.READ
                                } finally {
                                    busy = false
                                }
                            }
                        },
                        enabled = !busy,
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text(
                            if (busy) L.settings.companionProfile.loadingNotes else L.settings.companionProfile.readNotes,
                            fontSize = 11.5.sp
                        )
                    }
                } else {
                    OutlinedButton(
                        onClick = { confirmForget = true },
                        enabled = !busy,
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text(L.settings.companionProfile.forgetNotes, fontSize = 11.5.sp)
                    }
                }
            }

            if (saved) {
                Text(
                    L.settings.companionProfile.noteSaved,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            if (forgotten) {
                Text(
                    L.settings.companionProfile.noteForgotten,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            failure?.let { f ->
                Text(
                    when (f) {
                        NoteFailure.READ -> L.settings.companionProfile.noteReadError
                        NoteFailure.SAVE -> L.settings.companionProfile.noteSaveError
                        NoteFailure.FORGET -> L.settings.companionProfile.noteForgetError
                    },
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.error
                )
            }

            if (loaded) {
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        saved = false
                        forgotten = false
                        failure = null
                    },
                    enabled = !busy,
                    minLines = 3,
                    maxLines = 8,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                if (dirty) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        Button(
                            onClick = {
                                if (busy) return@Button
                                busy = true
                                saved = false
                                forgotten = false
                                failure = null
                                val writing = text
                                scope.launch {
                                    try {
                                        store.writeMemory(CompanionProfiles.DEFAULT_ID, category, writing)
                                        original = writing
                                        saved = true
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        failure = NoteFailure.SAVE
                                    } finally {
                                        busy = false
                                    }
                                }
                            },
                            enabled = !busy,
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                        ) {
                            Text(
                                if (busy) L.settings.companionProfile.saving else L.settings.companionProfile.saveNote,
                                fontSize = 11.5.sp
                            )
                        }
                    }
                }
            }
        }
    }

    if (confirmForget) {
        ForgetConfirmDialog(
            title = L.settings.companionProfile.forgetConfirmTitle(title),
            body = L.settings.companionProfile.forgetConfirmBody(title),
            enabled = !busy,
            onDismiss = { confirmForget = false },
            onConfirm = {
                confirmForget = false
                busy = true
                saved = false
                forgotten = false
                failure = null
                scope.launch {
                    try {
                        store.forgetMemory(CompanionProfiles.DEFAULT_ID, category)
                        original = ""
                        text = ""
                        loaded = true
                        forgotten = true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        failure = NoteFailure.FORGET
                    } finally {
                        busy = false
                    }
                }
            }
        )
    }
}

@Composable
private fun EpisodesMemorySection(
    store: CompanionStore,
    excludedFromContext: Boolean
) {
    val scope = rememberCoroutineScope()
    var dates by remember { mutableStateOf<List<LocalDate>?>(null) }
    var loadingDates by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var canLoadMore by remember { mutableStateOf(false) }
    var listFailure by remember { mutableStateOf(false) }
    var forgotten by remember { mutableStateOf(false) }

    var selectedDate by remember { mutableStateOf<LocalDate?>(null) }
    var episodeLoading by remember { mutableStateOf(false) }
    var episodeLoaded by remember { mutableStateOf(false) }
    var episodeOriginal by remember { mutableStateOf("") }
    var episodeText by remember { mutableStateOf("") }
    var episodeSaving by remember { mutableStateOf(false) }
    var episodeSaved by remember { mutableStateOf(false) }
    var episodeFailure by remember { mutableStateOf<EpisodeFailure?>(null) }
    var confirmForgetDate by remember { mutableStateOf<LocalDate?>(null) }
    var confirmForgetAll by remember { mutableStateOf(false) }

    fun loadFirstPage() {
        if (loadingDates) return
        loadingDates = true
        listFailure = false
        forgotten = false
        scope.launch {
            try {
                val page = store.listEpisodeDates(
                    CompanionProfiles.DEFAULT_ID,
                    limit = DEFAULT_EPISODE_PAGE_SIZE
                )
                dates = page
                canLoadMore = page.size >= DEFAULT_EPISODE_PAGE_SIZE
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                listFailure = true
            } finally {
                loadingDates = false
            }
        }
    }

    fun loadMore() {
        val before = dates?.lastOrNull() ?: return
        if (loadingMore) return
        loadingMore = true
        listFailure = false
        scope.launch {
            try {
                val page = store.listEpisodeDates(
                    CompanionProfiles.DEFAULT_ID,
                    beforeExclusive = before,
                    limit = DEFAULT_EPISODE_PAGE_SIZE
                )
                dates = (dates.orEmpty() + page).distinct()
                canLoadMore = page.size >= DEFAULT_EPISODE_PAGE_SIZE
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                listFailure = true
            } finally {
                loadingMore = false
            }
        }
    }

    fun openEpisode(date: LocalDate) {
        if (episodeLoading || episodeSaving) return
        selectedDate = date
        episodeLoaded = false
        episodeOriginal = ""
        episodeText = ""
        episodeSaved = false
        forgotten = false
        episodeFailure = null
        episodeLoading = true
        scope.launch {
            try {
                val content = store.readEpisode(CompanionProfiles.DEFAULT_ID, date)
                if (content == null) {
                    episodeFailure = EpisodeFailure.READ
                } else {
                    episodeOriginal = content
                    episodeText = content
                    episodeLoaded = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                episodeFailure = EpisodeFailure.READ
            } finally {
                episodeLoading = false
            }
        }
    }

    fun forgetEpisode(date: LocalDate) {
        episodeSaving = true
        episodeFailure = null
        scope.launch {
            try {
                store.forgetEpisode(CompanionProfiles.DEFAULT_ID, date)
                dates = dates.orEmpty().filterNot { it == date }
                if (selectedDate == date) {
                    selectedDate = null
                    episodeLoaded = false
                    episodeOriginal = ""
                    episodeText = ""
                }
                forgotten = true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                episodeFailure = EpisodeFailure.FORGET
            } finally {
                episodeSaving = false
            }
        }
    }

    fun forgetAllEpisodes() {
        episodeSaving = true
        episodeFailure = null
        listFailure = false
        scope.launch {
            try {
                store.forgetMemory(CompanionProfiles.DEFAULT_ID, CompanionMemoryCategory.EPISODES)
                dates = emptyList()
                canLoadMore = false
                selectedDate = null
                episodeLoaded = false
                episodeOriginal = ""
                episodeText = ""
                forgotten = true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                episodeFailure = EpisodeFailure.FORGET
            } finally {
                episodeSaving = false
            }
        }
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        L.settings.companionProfile.episodesTitle,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (excludedFromContext) {
                        Text(
                            L.settings.companionProfile.excluded,
                            fontSize = 10.5.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        )
                    }
                }
                if (dates == null) {
                    OutlinedButton(
                        onClick = { loadFirstPage() },
                        enabled = !loadingDates,
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text(
                            if (loadingDates) L.settings.companionProfile.loadingEpisodes else L.settings.companionProfile.loadEpisodes,
                            fontSize = 11.5.sp
                        )
                    }
                } else if (dates.orEmpty().isNotEmpty()) {
                    OutlinedButton(
                        onClick = { confirmForgetAll = true },
                        enabled = !episodeSaving,
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text(L.settings.companionProfile.forgetAllEpisodes, fontSize = 11.5.sp)
                    }
                }
            }

            Text(
                L.settings.companionProfile.episodesHint,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
            )

            if (forgotten) {
                Text(
                    L.settings.companionProfile.noteForgotten,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            if (listFailure) {
                Text(
                    L.settings.companionProfile.episodesLoadError,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.error
                )
            }

            val listed = dates
            if (listed != null) {
                if (listed.isEmpty()) {
                    Text(
                        L.settings.companionProfile.noEpisodes,
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                } else {
                    Column(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))) {
                        listed.forEach { date ->
                            val selected = date == selectedDate
                            Text(
                                text = L.settings.companionProfile.episodeOfDate(date.toString()),
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else Color.Transparent)
                                    .clickable(enabled = !episodeLoading && !episodeSaving) { openEpisode(date) }
                                    .padding(horizontal = 8.dp, vertical = 7.dp)
                            )
                        }
                    }
                    if (canLoadMore) {
                        TextButton(
                            onClick = { loadMore() },
                            enabled = !loadingMore
                        ) {
                            Text(
                                if (loadingMore) L.settings.companionProfile.loadingEpisodes else L.settings.companionProfile.loadOlderEpisodes,
                                fontSize = 11.5.sp
                            )
                        }
                    }
                }
            }

            episodeFailure?.let { f ->
                Text(
                    when (f) {
                        EpisodeFailure.LIST -> L.settings.companionProfile.episodesLoadError
                        EpisodeFailure.READ -> L.settings.companionProfile.episodeReadError
                        EpisodeFailure.SAVE -> L.settings.companionProfile.episodeSaveError
                        EpisodeFailure.FORGET -> L.settings.companionProfile.episodeForgetError
                    },
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.error
                )
            }

            val date = selectedDate
            if (date != null) {
                if (episodeLoading) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(6.dp))
                        Text(L.settings.companionProfile.loadingNotes, fontSize = 11.5.sp)
                    }
                } else if (episodeLoaded) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            L.settings.companionProfile.episodeOfDate(date.toString()),
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(
                            onClick = { confirmForgetDate = date },
                            enabled = !episodeSaving,
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(L.settings.companionProfile.forgetEpisode, fontSize = 11.5.sp)
                        }
                    }
                    OutlinedTextField(
                        value = episodeText,
                        onValueChange = {
                            episodeText = it
                            episodeSaved = false
                            episodeFailure = null
                        },
                        enabled = !episodeSaving,
                        minLines = 3,
                        maxLines = 8,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (episodeSaved) {
                        Text(
                            L.settings.companionProfile.noteSaved,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    if (episodeText != episodeOriginal) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            Button(
                                onClick = {
                                    if (episodeSaving) return@Button
                                    episodeSaving = true
                                    episodeSaved = false
                                    episodeFailure = null
                                    val writing = episodeText
                                    scope.launch {
                                        try {
                                            store.writeEpisode(CompanionProfiles.DEFAULT_ID, date, writing)
                                            episodeOriginal = writing
                                            episodeSaved = true
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            episodeFailure = EpisodeFailure.SAVE
                                        } finally {
                                            episodeSaving = false
                                        }
                                    }
                                },
                                enabled = !episodeSaving,
                                shape = RoundedCornerShape(8.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                            ) {
                                Text(
                                    if (episodeSaving) L.settings.companionProfile.saving else L.settings.companionProfile.saveNote,
                                    fontSize = 11.5.sp
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    confirmForgetDate?.let { date ->
        ForgetConfirmDialog(
            title = L.settings.companionProfile.forgetEpisodeConfirmTitle(date.toString()),
            body = L.settings.companionProfile.forgetEpisodeConfirmBody(date.toString()),
            enabled = !episodeSaving,
            onDismiss = { confirmForgetDate = null },
            onConfirm = {
                confirmForgetDate = null
                forgetEpisode(date)
            }
        )
    }

    if (confirmForgetAll) {
        ForgetConfirmDialog(
            title = L.settings.companionProfile.forgetAllEpisodesConfirmTitle,
            body = L.settings.companionProfile.forgetAllEpisodesConfirmBody,
            enabled = !episodeSaving,
            onDismiss = { confirmForgetAll = false },
            onConfirm = {
                confirmForgetAll = false
                forgetAllEpisodes()
            }
        )
    }
}

@Composable
private fun ForgetConfirmDialog(
    title: String,
    body: String,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (enabled) onDismiss() },
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = { Text(body) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = enabled,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
            ) {
                Text(L.settings.companionProfile.forgetAction)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = enabled) {
                Text(L.common.cancel)
            }
        }
    )
}
