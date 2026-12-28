package ai.antigem.ui.local

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import ai.antigem.ui.drawer.FocusMenu as DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.localllm.LocalLlmBridgeClient
import ai.antigem.data.localllm.LocalLlmEngine
import ai.antigem.data.localllm.LocalLlmModel
import ai.antigem.data.localllm.LocalLlm
import ai.antigem.data.localllm.LocalLlmStatus
import ai.antigem.ui.claude.ClaudeCard
import ai.antigem.ui.components.AppToastHelper
import ai.antigem.ui.components.ChatToastType
import ai.antigem.ui.components.LocalAccent
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ai.antigem.i18n.L

private fun localToast(msg: String, ok: Boolean = true) =
    AppToastHelper.showToast(msg, if (ok) ChatToastType.SUCCESS else ChatToastType.ERROR)

/** 8192 → "8K", 32000 → "32K". */
private fun kTokens(tokens: Int): String = "${if (tokens % 1024 == 0) tokens / 1024 else tokens / 1000}K"

private fun gb(bytes: Long): String = if (bytes >= 1_000_000_000) "%.1f GB".format(bytes / 1e9) else "%d MB".format(bytes / 1_000_000)

/** Context sizes offered for a model (tokens), up to what its file allows. */
private fun contextOptions(max: Int): List<Int> =
    (listOf(2048, 4096, 8192, 16384, 32000).filter { it <= max } + listOfNotNull(max.takeIf { it in 1..32000 })).distinct().sorted()

/**
 * Settings → On-device: download the LiteRT-LM runtime and models (the bridge does it, see pkg/localllm), pick GPU or
 * CPU and each model's context size. The downloaded models are the On-device agent's.
 */
@Composable
fun LocalModelsPage(onModelsChanged: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val client = remember { LocalLlmBridgeClient() }
    var status by remember { mutableStateOf<LocalLlmStatus?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var refreshTick by remember { mutableStateOf(0) }
    val engine by LocalLlmEngine.state.collectAsState()

    if (!LocalLlm.availableHere(context)) {
        ClaudeCard {
            Row(verticalAlignment = Alignment.Top) {
                Icon(Icons.Outlined.Info, null, tint = LocalAccent, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    L.local.modelsPage.onDeviceModelsRunInsideThis,
                    fontSize = 12.5.sp, lineHeight = 17.sp
                )
            }
        }
        return
    }

    suspend fun reload() {
        client.status()
            .onSuccess { s ->
                val before = status?.models?.filter { it.installed }?.map { it.id }?.toSet()
                status = s
                error = null
                // a download finished or a model was removed: the model picker changes
                if (before != null && before != s.models.filter { it.installed }.map { it.id }.toSet()) onModelsChanged()
            }
            .onFailure { error = it.message }
    }

    LaunchedEffect(Unit) { onModelsChanged() }
    // faster while something downloads; the loop pauses while the page is hidden
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(refreshTick, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                reload()
                val busy = status?.runtime?.download?.running == true || status?.models?.any { it.download?.running == true } == true
                delay(if (busy) 1_000 else 6_000)
            }
        }
    }

    fun act(block: suspend () -> Result<Unit>, ok: String? = null) {
        scope.launch {
            block().onSuccess { if (ok != null) localToast(ok) }.onFailure { localToast(it.message ?: L.local.modelsPage.failed, ok = false) }
            refreshTick++
        }
    }

    val s = status
    error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
    if (s == null) {
        Text(L.local.modelsPage.loading, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
        return
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // ---- runtime
        ClaudeCard {
            Text(L.local.modelsPage.runtime, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(
                L.local.modelsPage.googlesLitertLmVersionTheEngine(s.runtime.version, s.runtime.abi),
                fontSize = 12.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
            )
            Spacer(Modifier.height(8.dp))
            val dl = s.runtime.download
            when {
                !s.runtime.supported -> Text(L.local.modelsPage.thisPhonesProcessorIsNotSupported, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                dl?.running == true -> Progress(dl.fraction, L.local.modelsPage.downloadingTheRuntime) { act({ client.removeRuntime() }) }
                s.runtime.installed -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.CheckCircle, null, tint = LocalAccent, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(L.local.modelsPage.installedSize(gb(s.runtime.size)), fontSize = 12.5.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = { LocalLlmEngine.unload(); act({ client.removeRuntime() }, L.local.modelsPage.runtimeRemoved) }) { Text(L.local.modelsPage.remove) }
                }
                else -> {
                    dl?.error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 11.5.sp) }
                    Button(onClick = { act({ client.installRuntime() }) }, shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = LocalAccent)) {
                        Icon(Icons.Outlined.Download, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text(L.local.modelsPage.downloadRuntime)
                    }
                }
            }
        }

        // ---- engine
        ClaudeCard {
            Text(L.local.modelsPage.engine, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(
                L.local.modelsPage.theGpuIsMuchFasterIf,
                fontSize = 12.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("gpu" to "GPU", "cpu" to "CPU").forEach { (id, label) ->
                    FilterChip(
                        selected = s.backend == id,
                        onClick = { if (s.backend != id) { LocalLlmEngine.unload(); act({ client.setBackend(id) }) } },
                        label = { Text(label) },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = LocalAccent.copy(alpha = 0.2f))
                    )
                }
            }
            val loadedText = when {
                engine.loading != null -> L.local.modelsPage.loadingName(engine.loading)
                engine.loadedModel != null -> L.local.modelsPage.loadedLoadedmodelOnBackend(engine.loadedModel, engine.backend?.uppercase())
                engine.error != null -> L.local.modelsPage.lastLoadFailedError(engine.error)
                else -> L.local.modelsPage.noModelLoadedAModelLoads
            }
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(loadedText, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f), modifier = Modifier.weight(1f))
                if (engine.loadedModel != null) TextButton(onClick = { LocalLlmEngine.unload() }) { Text(L.local.modelsPage.unload) }
            }
        }

        // ---- models
        ClaudeCard {
            Text(L.local.modelsPage.models, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(
                L.local.modelsPage.downloadedModelsShowInTheModel,
                fontSize = 12.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
            )
            s.models.forEach { md ->
                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                ModelRow(md, runtimeReady = s.runtime.installed,
                    onDownload = { act({ client.download(md.id) }) },
                    onCancel = { act({ client.cancel(md.id) }) },
                    onDelete = {
                        if (engine.loadedModel == md.name) LocalLlmEngine.unload()
                        act({ client.delete(md.id) }, L.local.modelsPage.nameRemoved(md.name))
                    },
                    onContext = { tokens ->
                        if (engine.loadedModel == md.name) LocalLlmEngine.unload()
                        act({ client.setContext(md.id, tokens) })
                    })
            }
        }

        // ---- Hugging Face token
        ClaudeCard {
            var token by remember { mutableStateOf("") }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Lock, null, tint = LocalAccent, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(L.local.modelsPage.huggingFaceToken, fontWeight = FontWeight.Bold, fontSize = 14.sp, modifier = Modifier.weight(1f))
                Text(if (s.hf_token) L.local.modelsPage.set else L.local.modelsPage.notSet, fontSize = 12.sp, color = if (s.hf_token) LocalAccent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
            }
            Text(
                L.local.modelsPage.onlyForGatedModelsGemma3n,
                fontSize = 12.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = token, onValueChange = { token = it.trim() }, singleLine = true,
                placeholder = { Text("hf_…") }, visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )
            Row {
                TextButton(enabled = token.isNotBlank(), onClick = { val t = token; act({ client.setHfToken(t) }, L.local.modelsPage.tokenSaved); token = "" }) { Text(L.local.modelsPage.save) }
                if (s.hf_token) TextButton(onClick = { act({ client.setHfToken("") }, L.local.modelsPage.tokenRemoved) }) { Text(L.local.modelsPage.remove) }
            }
        }

        // ---- add by link
        ClaudeCard {
            var name by remember { mutableStateOf("") }
            var url by remember { mutableStateOf("") }
            Text(L.local.modelsPage.addAModelByLink, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(
                L.local.modelsPage.anyLitertlmFileLitertLmFormat,
                fontSize = 12.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(value = url, onValueChange = { url = it.trim() }, singleLine = true, label = { Text(L.local.modelsPage.linkToTheLitertlmFile) }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, label = { Text(L.local.modelsPage.nameOptional) }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp))
            OutlinedButton(enabled = url.isNotBlank(), shape = RoundedCornerShape(12.dp), onClick = {
                val n = name; val u = url
                act({ client.addCustom(n, u, 4096) }, L.local.modelsPage.addedNowDownloadIt)
                name = ""; url = ""
            }) { Text(L.local.modelsPage.add) }
        }
    }
}

@Composable
private fun ModelRow(
    md: LocalLlmModel,
    runtimeReady: Boolean,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    onContext: (Int) -> Unit
) {
    var contextMenu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(md.name, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                    if (md.installed) {
                        Spacer(Modifier.width(6.dp))
                        Icon(Icons.Outlined.CheckCircle, null, tint = LocalAccent, modifier = Modifier.size(14.dp))
                    }
                }
                val facts = listOfNotNull(
                    md.size.takeIf { it > 0 }?.let { gb(it) },
                    md.min_ram_gb.takeIf { it > 0 }?.let { L.local.modelsPage.countGbRam(it) },
                    localModelInputs(md),
                    if (md.gated) L.local.modelsPage.tokenNeeded else null
                ).joinToString(" · ")
                if (facts.isNotEmpty()) Text(facts, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
                md.description?.takeIf { it.isNotBlank() }?.let {
                    Text(it, fontSize = 11.5.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
                }
            }
            val dl = md.download
            when {
                dl?.running == true -> {}
                md.installed -> IconButton(onClick = onDelete) { Icon(Icons.Outlined.Delete, L.local.modelsPage.delete, tint = MaterialTheme.colorScheme.error) }
                else -> OutlinedButton(onClick = onDownload, enabled = runtimeReady, shape = RoundedCornerShape(12.dp)) {
                    Icon(Icons.Outlined.Download, null, Modifier.size(15.dp)); Spacer(Modifier.width(4.dp)); Text(L.local.modelsPage.get, fontSize = 12.5.sp)
                }
            }
        }
        md.download?.let { dl ->
            if (dl.running) Progress(dl.fraction, if (dl.total > 0) L.local.modelsPage.downloadingGbOfGb2(gb(dl.done), gb(dl.total)) else L.local.modelsPage.downloadingGb(gb(dl.done)), onCancel)
            dl.error?.takeIf { !dl.running }?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 11.5.sp, lineHeight = 15.sp) }
        }
        if (md.installed) {
            val engine by LocalLlmEngine.state.collectAsState()
            val inMemory = engine.loadedModel == md.name
            val loading = engine.loading == md.name
            if (inMemory || loading) Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Memory, null, tint = LocalAccent, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                    if (loading) L.local.models.loadingIntoMemory else L.local.models.inMemoryBackend(engine.backend?.uppercase()),
                    fontSize = 11.5.sp, color = LocalAccent, modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { LocalLlmEngine.unload(md.path) }) { Text(if (loading) L.local.models.stop else L.local.models.unload, fontSize = 12.sp) }
            }
        }
        if (!runtimeReady && !md.installed) Text(L.local.modelsPage.downloadTheRuntimeFirst, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
        // the context size: bigger holds longer chats but needs more memory and loads slower
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(L.local.modelsPage.context, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
            Spacer(Modifier.width(4.dp))
            TextButton(onClick = { contextMenu = true }) { Text(L.local.modelsPage.sizeTokens(kTokens(md.context)), fontSize = 12.sp) }
            DropdownMenu(expanded = contextMenu, onDismissRequest = { contextMenu = false }) {
                contextOptions(md.max_context).forEach { c ->
                    DropdownMenuItem(text = { Text(L.local.modelsPage.sizeTokens(kTokens(c))) }, onClick = { contextMenu = false; if (c != md.context) onContext(c) })
                }
            }
        }
    }
}

@Composable
private fun Progress(fraction: Float?, label: String, onCancel: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, fontSize = 11.5.sp, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
            IconButton(onClick = onCancel, modifier = Modifier.size(28.dp)) { Icon(Icons.Outlined.Close, L.local.modelsPage.stop, modifier = Modifier.size(16.dp)) }
        }
        if (fraction != null) LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth(), color = LocalAccent)
        else LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = LocalAccent)
    }
}
