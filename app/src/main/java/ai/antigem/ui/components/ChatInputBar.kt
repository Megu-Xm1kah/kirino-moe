package ai.antigem.ui.components

import android.Manifest
import android.content.Intent
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.content.ReceiveContentListener
import androidx.compose.foundation.content.TransferableContent
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.content.contentReceiver
import ai.antigem.theme.isAppInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.ImageNotSupported
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.ScheduleSend
import androidx.compose.material.icons.rounded.CloseFullscreen
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.HeadsetMic
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import android.net.Uri
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import ai.antigem.domain.model.AiModel
import ai.antigem.domain.model.ChatAttachment
import ai.antigem.domain.model.ModelFamily
import ai.antigem.domain.model.ModelQuota
import ai.antigem.ui.teams.readableAccentOn
import ai.antigem.domain.model.ThinkingPreference
import ai.antigem.theme.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import ai.antigem.i18n.L

/**
 * Elegant 4-bar audio waveform icon matching Claude's signature voice mode button.
 */
@Composable
fun ClaudeWaveformIcon(
    modifier: Modifier = Modifier,
    color: Color = Color.Black
) {
    Canvas(modifier = modifier.size(16.dp)) {
        val barWidth = 2.2.dp.toPx()
        val spacing = 1.8.dp.toPx()
        val heights = listOf(0.35f, 0.75f, 1.0f, 0.5f)
        val totalWidth = heights.size * barWidth + (heights.size - 1) * spacing
        val startX = (size.width - totalWidth) / 2f
        val centerY = size.height / 2f

        heights.forEachIndexed { index, fraction ->
            val barHeight = size.height * fraction
            val x = startX + index * (barWidth + spacing)
            val top = centerY - barHeight / 2f
            drawRoundRect(
                color = color,
                topLeft = Offset(x, top),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
            )
        }
    }
}

/**
 * Live audio waveform visualizer that dynamically draws bars reflecting
 * real-time microphone input volume amplitude.
 */
@Composable
fun LiveAudioWaveform(
    amplitudes: List<Float>,
    isPaused: Boolean,
    modifier: Modifier = Modifier,
    barColor: Color = Color.Unspecified
) {
    val windowColors = LocalWindowColors.current
    val resolvedBarColor = if (barColor == Color.Unspecified) windowColors.danger else barColor
    Canvas(modifier = modifier) {
        val count = amplitudes.size.coerceAtLeast(1)
        val spacing = 2.dp.toPx()
        val totalSpacing = spacing * (count - 1)
        val availableWidth = size.width - totalSpacing
        val barWidth = (availableWidth / count).coerceIn(2.dp.toPx(), 4.dp.toPx())
        val maxHeight = size.height
        val midY = maxHeight / 2f

        for (i in amplitudes.indices) {
            val amp = amplitudes[i]
            val barHeight = (maxHeight * amp).coerceAtLeast(3.dp.toPx())
            val x = i * (barWidth + spacing)
            val top = midY - (barHeight / 2f)

            drawRoundRect(
                color = if (isPaused) resolvedBarColor.copy(alpha = 0.35f) else resolvedBarColor,
                topLeft = Offset(x, top),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
            )
        }
    }
}

/**
 * Claude Android style unified input bar:
 * - Single rounded container enclosing text field, attachments, [+] button, model selector pill, and voice recorder / send button.
 * - Dynamic microphone icon with native MediaRecorder audio recording, stop & attach, or direct send.
 */
/**
 * Lets the keyboard insert images into the box (Gboard asks the box which content it takes; without this it says
 * "Kirino doesn't support image insertion here") and lets Paste take a copied image. The files go to [onUris]; any text
 * is left for the box to insert as usual.
 */
@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.pastedFilesReceiver(onUris: (List<Uri>) -> Unit): Modifier = contentReceiver(object : ReceiveContentListener {
    override fun onReceive(transferableContent: TransferableContent): TransferableContent? {
        val uris = mutableListOf<Uri>()
        val rest = transferableContent.consume { item -> item.uri?.also { uris += it } != null }
        if (uris.isNotEmpty()) onUris(uris)
        return rest
    }
})

@Composable
fun ChatInputBar(
    selectedModel: AiModel,
    quota: ModelQuota?,
    thinkingPreference: ThinkingPreference,
    /** The typed text; the keyboard edits it directly, so typing never waits on the screen redrawing. */
    textFieldState: TextFieldState,
    onOpenModelSelector: () -> Unit,
    /** The little arrow on the model chip; off where the model cannot be changed from this bar. */
    showModelArrow: Boolean = true,
    onOpenThinkingSelector: () -> Unit,
    isStreaming: Boolean,
    isBackgroundActive: Boolean = false,
    onSendMessage: (String) -> Unit,
    onStopStreaming: () -> Unit,
    attachments: List<ChatAttachment> = emptyList(),
    isUploadingAttachment: Boolean = false,
    /** Files being copied to the agent's machine: attachment id → 0..1. */
    attachmentProgress: Map<String, Float> = emptyMap(),
    onRemoveAttachment: (String) -> Unit = {},
    onAddAttachment: (ChatAttachment) -> Unit = {},
    onAttachClick: () -> Unit = {},
    /** The [+] attachment button (off for a room that cannot take attachments). */
    showAttach: Boolean = true,
    /** The Lock toggle: true keeps the draft text and attachments with their chat, false carries them to the next one. */
    composerLocked: Boolean = true,
    onToggleComposerLock: (() -> Unit)? = null,
    /**
     * Images or files put into the box from outside: the keyboard's clipboard or image insert (Gboard), or Paste of a
     * copied image. They become attachments; pasted text still goes into the box. Null: the box takes text only.
     */
    onPasteUris: ((List<Uri>) -> Unit)? = null,
    onTranscribeAudioFile: ((File, onDone: (String) -> Unit, onError: (String) -> Unit) -> Unit)? = null,
    isTranscribingAudio: Boolean = false,
    speechManager: ai.antigem.data.audio.SpeechTranscriber? = null,
    cascadeId: String = "",
    isOnline: Boolean = true,
    isAuth: Boolean = true,
    /** Shown when sending is blocked because [isOnline] is false. */
    offlineMessage: String = L.components.chatInputBar.serverIsOfflineStartTheServer,
    /** The agent cannot read audio (Claude): the mic records and transcribes to text instead of attaching a file. */
    voiceNotesAsText: Boolean = false,
    /** The agent has no voice input: no dictation or voice-note buttons; Send stays in their place. */
    voiceEnabled: Boolean = true,
    /**
     * The agent's model takes audio (Antigravity): the mic records a voice note it hears. Off: only dictation (the
     * speech becomes text in the box), and an inactive Send where the mic was.
     */
    voiceNotesEnabled: Boolean = true,
    focusRequester: FocusRequester = remember { FocusRequester() },
    /** Messages sent while the agent was working, waiting to be delivered (card above the box). */
    queuedMessages: List<ai.antigem.domain.model.QueuedMessage> = emptyList(),
    onSendQueuedNow: (String) -> Unit = {},
    onDeleteQueued: (String) -> Unit = {},
    /** Antigravity chats: start a live voice call with the agent (null = no call button). */
    onStartVoiceCall: (() -> Unit)? = null,
    /** A voice call is running (the call button lights up and opens it). */
    voiceCallActive: Boolean = false,
    /**
     * The text box fills the height it is given (pass a [modifier] with a weight): a big editor, with the buttons row
     * still at its bottom. Its button shows in the box's top-right corner from the third line of text on.
     */
    expanded: Boolean = false,
    onExpandedChange: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
    onToggleSlashCommands: (() -> Unit)? = null,
    slashCommandsOpen: Boolean = false,
    /** Artifacts in this chat (the pill beside `/`); the pill shows only with a count and a handler. */
    artifactsCount: Int = 0,
    onShowArtifacts: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val windowColors = LocalWindowColors.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val coroutineScope = rememberCoroutineScope()
    val isDark = isAppInDarkTheme()
    val haptic = LocalHapticFeedback.current
    // one crisp theme-derived hairline around the composer
    val composerBorder = windowColors.border.copy(alpha = if (isDark) 0.55f else 0.8f)
    val appearance = LocalWindowTheme.current.appearance
    val composerOverride = appearance?.componentOverride("composer")
    val composerStyle = appearance?.componentStyle("composer")
    val chatMaterial = rememberSurfaceMaterial(SurfaceKind.CHAT)
    val composerFallbackShape = chatMaterial.cornerDp?.let { RoundedCornerShape(it) }
        ?: RoundedCornerShape(24.dp)
    val composerShape = resolveComponentShape(composerStyle?.cornerDp, composerFallbackShape)
    val composerBorderWidth = composerStyle?.borderDp?.let { it.dp }
        ?: chatMaterial.borderDp
        ?: 1.dp
    val composerUsesComponentMaterial = shouldApplyComponentMaterial(
        hasRawOverride = composerOverride != null,
        tintColor = composerStyle?.tintColor
    )
    val composerMaterial = when {
        composerUsesComponentMaterial -> Modifier.componentMaterial(
            key = "composer",
            shape = composerShape,
            fallbackFill = windowColors.card,
            fallbackWidth = composerBorderWidth
        )
        chatMaterial.customized -> Modifier
            .wallpaperBackdropMaterial(
                surface = SurfaceKind.CHAT,
                shape = composerShape,
                fill = windowColors.card,
                opacity = chatMaterial.opacity,
                borderWidth = 0.dp,
                borderColor = Color.Transparent,
                blurDp = chatMaterial.blurDp
            )
            .appearanceBorder(
                style = composerStyle,
                edge = AppearanceEdge.COMPONENT,
                shape = composerShape,
                fallbackColor = composerBorder,
                fallbackWidth = composerBorderWidth
            )
        else -> Modifier.appearanceBorder(
            style = composerStyle,
            edge = AppearanceEdge.COMPONENT,
            shape = composerShape,
            fallbackColor = composerBorder,
            fallbackWidth = composerBorderWidth
        )
    }
    val composerSurfaceColor =
        if (composerUsesComponentMaterial || chatMaterial.customized) Color.Transparent
        else windowColors.card

    // Audio recording & Speech-to-Text state
    var recordMode by remember { mutableStateOf(AudioRecordMode.VOICE_NOTE) }
    var isLiveDictating by remember { mutableStateOf(false) }
    var isDictationPaused by remember { mutableStateOf(false) }
    var baseTextBeforeDictation by remember { mutableStateOf("") }
    var pendingActionAfterPermission by remember { mutableStateOf<String?>(null) }

    var isRecordingAudio by remember { mutableStateOf(false) }
    var isRecordingPaused by remember { mutableStateOf(false) }
    var recordingDurationSeconds by remember { mutableIntStateOf(0) }
    var mediaRecorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var currentRecordingFile by remember { mutableStateOf<File?>(null) }
    var recordingJob by remember { mutableStateOf<Job?>(null) }
    val waveformAmplitudes = remember { mutableStateListOf<Float>() }

    // Stream live waveform amplitudes from AGY speech manager when active
    LaunchedEffect(isRecordingAudio, isLiveDictating, recordMode, speechManager) {
        if ((isRecordingAudio || isLiveDictating) && speechManager != null) {
            speechManager.latestAmplitude.collect { amp ->
                if (waveformAmplitudes.size >= 24) {
                    waveformAmplitudes.removeAt(0)
                }
                waveformAmplitudes.add(amp)
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            try {
                mediaRecorder?.stop()
                mediaRecorder?.release()
            } catch (_: Exception) {}
            speechManager?.cancelTranscriptionSession()
        }
    }

    fun startAudioRecording() {
        val hasPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasPermission) {
            return
        }

        // set until the recorder has started, so a failed prepare()/start() releases it
        var unstartedRecorder: MediaRecorder? = null
        try {
            val audioFile = File(context.cacheDir, "voice_note_${System.currentTimeMillis()}.m4a")
            currentRecordingFile = audioFile

            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            unstartedRecorder = recorder

            recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            recorder.setAudioEncodingBitRate(128000)
            recorder.setAudioSamplingRate(44100)
            recorder.setOutputFile(audioFile.absolutePath)
            recorder.prepare()
            recorder.start()
            unstartedRecorder = null

            mediaRecorder = recorder
            isRecordingAudio = true
            isRecordingPaused = false
            recordingDurationSeconds = 0
            waveformAmplitudes.clear()
            repeat(24) { waveformAmplitudes.add(0.08f) }

            recordingJob = coroutineScope.launch {
                var msElapsed = 0L
                while (isRecordingAudio && isActive) {
                    delay(50)
                    if (!isRecordingPaused) {
                        msElapsed += 50
                        if (msElapsed >= 1000) {
                            msElapsed -= 1000
                            recordingDurationSeconds++
                        }

                        val maxAmp = try {
                            recorder.maxAmplitude
                        } catch (_: Exception) { 0 }

                        val normalized = (maxAmp.toFloat() / 22000f).coerceIn(0f, 1f)
                        val target = (normalized * 0.92f + 0.08f).coerceIn(0.08f, 1f)

                        if (waveformAmplitudes.size >= 24) {
                            waveformAmplitudes.removeAt(0)
                        }
                        waveformAmplitudes.add(target)
                    } else {
                        if (waveformAmplitudes.size >= 24) {
                            waveformAmplitudes.removeAt(0)
                        }
                        val last = waveformAmplitudes.lastOrNull() ?: 0.08f
                        waveformAmplitudes.add((last * 0.85f).coerceAtLeast(0.08f))
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("ChatInputBar", "Failed to start recording: ${e.message}")
            unstartedRecorder?.let { runCatching { it.release() } }
            Toast.makeText(context, L.components.chatInputBar.couldNotStartAudioRecording, Toast.LENGTH_SHORT).show()
        }
    }

    fun togglePauseAudioRecording() {
        if (recordMode == AudioRecordMode.TRANSCRIBE) {
            if (isRecordingPaused) speechManager?.resumeTranscriptionSession() else speechManager?.pauseTranscriptionSession()
            isRecordingPaused = !isRecordingPaused
            return
        }
        val rec = mediaRecorder ?: return
        try {
            if (isRecordingPaused) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    rec.resume()
                }
                isRecordingPaused = false
            } else {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    rec.pause()
                }
                isRecordingPaused = true
            }
        } catch (e: Exception) {
            Log.w("ChatInputBar", "Error toggling pause: ${e.message}")
        }
    }

    var startLiveDictationAction by remember { mutableStateOf<() -> Unit>({}) }
    var startAutoTranscribeAction by remember { mutableStateOf<() -> Unit>({}) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            when (pendingActionAfterPermission) {
                "LIVE_DICTATION" -> startLiveDictationAction()
                "AUTO_TRANSCRIBE" -> startAutoTranscribeAction()
                else -> startAudioRecording()
            }
        } else {
            Toast.makeText(context, L.components.chatInputBar.microphonePermissionRequiredForSpeech, Toast.LENGTH_SHORT).show()
        }
        pendingActionAfterPermission = null
    }

    fun triggerMicClick() {
        val hasPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (hasPermission) {
            startAudioRecording()
        } else {
            pendingActionAfterPermission = "AUDIO_RECORDING"
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun cancelAudioRecording() {
        if (recordMode == AudioRecordMode.TRANSCRIBE) {
            speechManager?.cancelTranscriptionSession()
        }
        val file = currentRecordingFile
        recordingJob?.cancel()
        try {
            mediaRecorder?.stop()
            mediaRecorder?.release()
        } catch (_: Exception) {}
        finally {
            mediaRecorder = null
            isRecordingAudio = false
            isRecordingPaused = false
            currentRecordingFile = null
            recordingDurationSeconds = 0
            waveformAmplitudes.clear()
            recordMode = AudioRecordMode.VOICE_NOTE
        }
        file?.delete()
    }

    fun startLiveDictation() {
        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasPerm) {
            pendingActionAfterPermission = "LIVE_DICTATION"
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }

        val sm = speechManager
        if (sm == null) {
            Toast.makeText(context, L.components.chatInputBar.speechServiceUnavailable, Toast.LENGTH_SHORT).show()
            return
        }

        baseTextBeforeDictation = textFieldState.text.toString()
        isLiveDictating = true
        isDictationPaused = false
        recordMode = AudioRecordMode.LIVE_DICTATION

        val selStart = textFieldState.selection.start.coerceIn(0, textFieldState.text.length)
        val selEnd = textFieldState.selection.end.coerceIn(0, textFieldState.text.length)
        val pre = textFieldState.text.substring(0, selStart)
        val post = textFieldState.text.substring(selEnd)

        sm.startTranscriptionSession(
            scope = coroutineScope,
            cascadeId = cascadeId,
            preCursorText = pre,
            postCursorText = post,
            onPartialText = { partial ->
                val sep = if (baseTextBeforeDictation.isNotBlank() && !baseTextBeforeDictation.endsWith(" ")) " " else ""
                val combined = baseTextBeforeDictation + sep + partial
                textFieldState.setTextAndPlaceCursorAtEnd(combined)
            },
            onFinalText = { finalText ->
                val sep = if (baseTextBeforeDictation.isNotBlank() && !baseTextBeforeDictation.endsWith(" ")) " " else ""
                val combined = baseTextBeforeDictation + sep + finalText
                textFieldState.setTextAndPlaceCursorAtEnd(combined)
                baseTextBeforeDictation = combined
            },
            onError = { err ->
                Toast.makeText(context, L.components.chatInputBar.dictationErr(err), Toast.LENGTH_SHORT).show()
                isLiveDictating = false
                isDictationPaused = false
                recordMode = AudioRecordMode.VOICE_NOTE
            }
        )
    }
    startLiveDictationAction = { startLiveDictation() }

    fun stopLiveDictation() {
        // The field already shows every utterance (finals via onFinalText, the unfinished one via onPartialText), so
        // stop adds nothing; appending the stop text again duplicated it once the utterance had been finalized.
        speechManager?.stopTranscriptionSession()
        isLiveDictating = false
        isDictationPaused = false
        recordMode = AudioRecordMode.VOICE_NOTE
    }

    fun startAutoTranscribe() {
        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasPerm) {
            pendingActionAfterPermission = "AUTO_TRANSCRIBE"
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }

        val sm = speechManager
        if (sm == null) {
            Toast.makeText(context, L.components.chatInputBar.speechServiceUnavailable, Toast.LENGTH_SHORT).show()
            return
        }

        baseTextBeforeDictation = textFieldState.text.toString()
        recordMode = AudioRecordMode.TRANSCRIBE
        isRecordingAudio = true
        isRecordingPaused = false
        recordingDurationSeconds = 0
        waveformAmplitudes.clear()
        repeat(24) { waveformAmplitudes.add(0.08f) }

        recordingJob = coroutineScope.launch {
            while (isRecordingAudio && isActive) {
                delay(1000)
                if (!isRecordingPaused) {
                    recordingDurationSeconds++
                }
            }
        }

        val selStart = textFieldState.selection.start.coerceIn(0, textFieldState.text.length)
        val selEnd = textFieldState.selection.end.coerceIn(0, textFieldState.text.length)
        val pre = textFieldState.text.substring(0, selStart)
        val post = textFieldState.text.substring(selEnd)

        sm.startTranscriptionSession(
            scope = coroutineScope,
            cascadeId = cascadeId,
            preCursorText = pre,
            postCursorText = post,
            onPartialText = { /* In auto transcribe mode, we finalize upon tapping stop */ },
            onFinalText = { finalText ->
                val sep = if (baseTextBeforeDictation.isNotBlank() && !baseTextBeforeDictation.endsWith(" ")) " " else ""
                val combined = baseTextBeforeDictation + sep + finalText
                textFieldState.setTextAndPlaceCursorAtEnd(combined)
            },
            onError = { err ->
                Toast.makeText(context, L.components.chatInputBar.transcribeErr(err), Toast.LENGTH_SHORT).show()
                cancelAudioRecording()
            }
        )
    }
    startAutoTranscribeAction = { startAutoTranscribe() }

    fun stopAudioRecording(andSend: Boolean) {
        val currentMode = recordMode
        val dur = recordingDurationSeconds
        recordingJob?.cancel()

        if (currentMode == AudioRecordMode.TRANSCRIBE) {
            speechManager?.stopTranscriptionSession { finalText ->
                if (finalText.isNotBlank()) {
                    val cur = baseTextBeforeDictation
                    val sep = if (cur.isNotBlank() && !cur.endsWith(" ")) " " else ""
                    val combined = cur + sep + finalText
                    textFieldState.setTextAndPlaceCursorAtEnd(combined)
                    if (andSend) {
                        if (!isAuth) {
                            Toast.makeText(context, L.components.chatInputBar.pleaseSignInFirstToSend, Toast.LENGTH_SHORT).show()
                        } else {
                            onSendMessage(combined.trim())
                            textFieldState.clearText()
                        }
                    }
                } else {
                    Toast.makeText(context, L.components.chatInputBar.noSpeechRecognized, Toast.LENGTH_SHORT).show()
                }
            }
            isRecordingAudio = false
            isRecordingPaused = false
            recordingDurationSeconds = 0
            waveformAmplitudes.clear()
            recordMode = AudioRecordMode.VOICE_NOTE
            return
        }

        val file = currentRecordingFile
        try {
            mediaRecorder?.stop()
            mediaRecorder?.release()
        } catch (e: Exception) {
            Log.w("ChatInputBar", "Error stopping recorder: ${e.message}")
        } finally {
            mediaRecorder = null
            isRecordingAudio = false
            isRecordingPaused = false
            currentRecordingFile = null
            recordingDurationSeconds = 0
            waveformAmplitudes.clear()
            recordMode = AudioRecordMode.VOICE_NOTE
        }

        if (file != null && file.exists() && file.length() > 0) {
            val att = ChatAttachment(
                id = UUID.randomUUID().toString(),
                name = "Voice Note (${formatAudioDuration(dur)})",
                path = file.absolutePath,
                isAudio = true,
                durationSeconds = dur,
                size = file.length(),
                mimeType = "audio/mp4"
            )

            if (andSend) {
                if (!isAuth) {
                    Toast.makeText(context, L.components.chatInputBar.pleaseSignInFirstToSend, Toast.LENGTH_SHORT).show()
                    onAddAttachment(att)
                } else {
                    onAddAttachment(att)
                    val trimmed = textFieldState.text.toString().trim()
                    onSendMessage(trimmed)
                    textFieldState.clearText()
                }
            } else {
                onAddAttachment(att)
            }
        }
    }

    // derived, so the bar redraws only when the box turns empty / non-empty, not on every key press
    val hasText by remember(textFieldState) { derivedStateOf { textFieldState.text.isNotBlank() } }
    val canSend = hasText || attachments.isNotEmpty()
    // attachments still being prepared or copied must be ready first (they go with the message)
    val attachmentsBusy = isUploadingAttachment || attachmentProgress.isNotEmpty()
    val familyColor = if (selectedModel.family == ModelFamily.CLAUDE) windowColors.primary else windowColors.info
    // Only the main chat supplies the lock callback. Teams and Studio can coexist with a retained chat.
    val chatComposer = onToggleComposerLock != null
    val widthDp = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp
    val edgePadding = if (chatComposer) (widthDp * 0.035f).dp.coerceIn(12.dp, 24.dp) else 14.dp
    val pillShape = RoundedCornerShape(18.dp)
    val pillBackground = if (chatComposer) {
        Color.Black.copy(alpha = 0.16f).compositeOver(composerSurfaceColor)
    } else MaterialTheme.colorScheme.background
    val actionPillBorder = BorderStroke(
        if (chatComposer) 0.5.dp else 1.dp,
        MaterialTheme.colorScheme.onSurface.copy(alpha = if (chatComposer) 0.07f else 0.12f)
    )
    val pillWeight = if (chatComposer) FontWeight.Medium else FontWeight.SemiBold
    val fileLinkHandler = LocalFileLinkHandler.current
    var previewImageUrl by remember { mutableStateOf<String?>(null) }
    // lines of the typed text (all of them, also those scrolled out of the 6-line box): the expand button from 3 on
    var textLineCount by remember { mutableIntStateOf(0) }
    val showExpandButton = expanded || textLineCount >= 3
    val talkBackOn = rememberTalkBackOn()
    // a voice note replaces the text box with the recording row: back to the normal size
    LaunchedEffect(isRecordingAudio) { if (isRecordingAudio && expanded) onExpandedChange(false) }

    if (previewImageUrl != null) {
        FullScreenImageDialog(
            imageUrl = previewImageUrl!!,
            title = L.components.chatInputBar.attachmentPreview,
            onDismiss = { previewImageUrl = null }
        )
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        // see-through over the theme's wallpaper (TEST, see ThemeExtras); the input card below stays solid
        color = ai.antigem.theme.chatPartBackground()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (expanded) Modifier.fillMaxHeight() else Modifier)
                .padding(
                    horizontal = edgePadding,
                    vertical = if (chatComposer) 5.dp else 6.dp
                )
        ) {
            QueuedMessagesCard(
                messages = queuedMessages,
                onSendNow = onSendQueuedNow,
                onDelete = onDeleteQueued,
                modifier = Modifier.padding(bottom = 6.dp)
            )

            // Claude-style unified rounded input card
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (expanded) Modifier.weight(1f) else Modifier)
                    .then(composerMaterial),
                shape = composerShape,
                color = composerSurfaceColor,
                border = null
            ) {
                if (isRecordingAudio) {
                    val infiniteTransition = rememberInfiniteTransition(label = "recPulse")
                    val pulseAlpha by infiniteTransition.animateFloat(
                        initialValue = 0.25f,
                        targetValue = 1f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(600, easing = FastOutSlowInEasing),
                            repeatMode = RepeatMode.Reverse
                        ),
                        label = "recAlpha"
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Pulsing red recording dot (steady amber if paused)
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(
                                    if (isRecordingPaused) windowColors.warning
                                    else windowColors.danger.copy(alpha = pulseAlpha)
                                )
                                // TalkBack says "Recording" / "Recording paused" (remembered: the pulse redraws this every frame)
                                .then(remember(isRecordingPaused) {
                                    Modifier.semantics {
                                        contentDescription = if (isRecordingPaused) L.components.a11y.recordingPaused else L.components.a11y.recording
                                        liveRegion = LiveRegionMode.Polite
                                    }
                                })
                        )

                        Spacer(modifier = Modifier.width(6.dp))

                        // Duration timer
                        Text(
                            text = formatAudioDuration(recordingDurationSeconds),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            color = if (isRecordingPaused) windowColors.warning else MaterialTheme.colorScheme.onSurface
                        )

                        if (recordMode == AudioRecordMode.TRANSCRIBE) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = windowColors.primary.copy(alpha = 0.15f)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.GraphicEq,
                                        contentDescription = null,
                                        modifier = Modifier.size(10.dp),
                                        tint = windowColors.primary
                                    )
                                    Spacer(modifier = Modifier.width(2.dp))
                                    Text(
                                        text = L.components.chatInputBar.transcribe,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = windowColors.primary
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.width(6.dp))

                        // Real-time live audio waveform visualizer based on speaking volume
                        LiveAudioWaveform(
                            amplitudes = waveformAmplitudes,
                            isPaused = isRecordingPaused,
                            modifier = Modifier
                                .weight(1f)
                                .height(26.dp)
                                .padding(horizontal = 4.dp)
                                .clearAndSetSemantics { },
                            barColor = if (isRecordingPaused) windowColors.warning else windowColors.danger
                        )

                        Spacer(modifier = Modifier.width(4.dp))

                        // 1. Pause / Resume button
                        Surface(
                            onClick = { togglePauseAudioRecording() },
                            shape = CircleShape,
                            color = if (isRecordingPaused) windowColors.warning.copy(alpha = 0.15f) else MaterialTheme.colorScheme.background,
                            border = BorderStroke(1.dp, if (isRecordingPaused) windowColors.warning else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f)),
                            modifier = Modifier.size(34.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = if (isRecordingPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                                    contentDescription = if (isRecordingPaused) L.components.chatInputBar.resume else L.common.pause,
                                    tint = if (isRecordingPaused) windowColors.warning else MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(4.dp))

                        // 2. Cancel / Discard
                        IconButton(
                            onClick = { cancelAudioRecording() },
                            modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = L.components.chatInputBar.cancelRecording,
                                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        Spacer(modifier = Modifier.width(4.dp))

                        // 3. Stop & Attach
                        Surface(
                            onClick = { stopAudioRecording(andSend = false) },
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.background,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f)),
                            modifier = Modifier.size(34.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.Stop,
                                    contentDescription = L.components.chatInputBar.stopAttach,
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(6.dp))

                        // 4. Send directly
                        Surface(
                            onClick = { stopAudioRecording(andSend = true) },
                            shape = CircleShape,
                            color = windowColors.primary,
                            modifier = Modifier.size(34.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.ArrowUpward,
                                    contentDescription = L.components.chatInputBar.sendVoiceNote,
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(if (expanded) Modifier.fillMaxHeight() else Modifier)
                            .padding(if (chatComposer) 0.dp else 6.dp)
                    ) {
                        // Live Dictation Listening Banner with Pause / Resume and Stop
                        if (isLiveDictating) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (isDictationPaused) windowColors.warning.copy(alpha = 0.12f) else windowColors.info.copy(alpha = 0.12f),
                                border = BorderStroke(
                                    1.dp,
                                    if (isDictationPaused) windowColors.warning.copy(alpha = 0.4f) else windowColors.info.copy(alpha = 0.4f)
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 4.dp, vertical = 4.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(if (isDictationPaused) windowColors.warning else windowColors.danger)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = if (isDictationPaused) L.components.chatInputBar.dictationPausedTapResumeToSpeak else L.components.chatInputBar.listeningSpeakNow,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }
                                    )

                                    // Pause / Resume button
                                    Surface(
                                        onClick = {
                                            if (isDictationPaused) {
                                                speechManager?.resumeTranscriptionSession()
                                                isDictationPaused = false
                                            } else {
                                                speechManager?.pauseTranscriptionSession()
                                                isDictationPaused = true
                                            }
                                        },
                                        shape = CircleShape,
                                        color = if (isDictationPaused) windowColors.warning.copy(alpha = 0.18f) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
                                        modifier = Modifier.size(26.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = if (isDictationPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                                                contentDescription = if (isDictationPaused) L.components.chatInputBar.resume else L.common.pause,
                                                tint = if (isDictationPaused) windowColors.warning else MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(15.dp)
                                            )
                                        }
                                    }

                                    Spacer(modifier = Modifier.width(6.dp))

                                    // Stop button
                                    Surface(
                                        onClick = { stopLiveDictation() },
                                        shape = CircleShape,
                                        color = windowColors.danger.copy(alpha = 0.12f),
                                        modifier = Modifier.size(26.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = Icons.Default.Stop,
                                                contentDescription = L.common.stop,
                                                tint = windowColors.danger,
                                                modifier = Modifier.size(15.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Audio Transcribing Banner
                        if (isTranscribingAudio) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = windowColors.primary.copy(alpha = 0.12f),
                                border = BorderStroke(1.dp, windowColors.primary.copy(alpha = 0.4f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 4.dp, vertical = 4.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(13.dp),
                                        strokeWidth = 2.dp,
                                        color = windowColors.primary
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = L.components.chatInputBar.transcribingAudioViaAgyHub,
                                        fontSize = 12.sp,
                                        color = windowColors.primary,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                                    )
                                }
                            }
                        }

                        // 1. Text Field Area on Top
                        val pasteReceiver = remember(onPasteUris) { onPasteUris?.let { Modifier.pastedFilesReceiver(it) } ?: Modifier }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(if (expanded) Modifier.weight(1f) else Modifier)
                        ) {
                        TextField(
                        state = textFieldState,
                        placeholder = {
                            Text(
                                text = L.components.chatInputBar.replyToValue(selectedModel.displayName.split(" ").firstOrNull() ?: L.components.chatInputBar.gemini),
                                fontSize = 15.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.42f)
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(if (expanded) Modifier.fillMaxHeight() else Modifier)
                            .focusRequester(focusRequester)
                            .then(pasteReceiver)
                            .padding(horizontal = 4.dp, vertical = if (chatComposer) 0.dp else 2.dp),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            disabledContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            focusedTextColor = MaterialTheme.colorScheme.onSurface,
                            unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                            cursorColor = windowColors.primary
                        ),
                        textStyle = TextStyle(
                            fontSize = 15.sp,
                            lineHeight = if (chatComposer) 22.sp else 21.sp
                        ),
                        // expanded: as tall as the box, longer text scrolls inside
                        lineLimits = if (expanded) TextFieldLineLimits.MultiLine() else TextFieldLineLimits.MultiLine(maxHeightInLines = 6),
                        onTextLayout = { getResult -> textLineCount = getResult()?.lineCount ?: 0 },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default)
                    )
                        // Expand / shrink, in the top-right corner beside the first line. The text ends 20dp before the
                        // box's edge (the field's own padding), so the icon fits there without covering any of it.
                        if (showExpandButton) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .offset(x = 4.dp, y = 14.dp)
                                    .a11yMinTouchTarget(talkBackOn)
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .clickable(role = Role.Button) { onExpandedChange(!expanded) },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (expanded) Icons.Rounded.CloseFullscreen else Icons.Rounded.OpenInFull,
                                    contentDescription = if (expanded) L.components.chatInputBar.shrinkTheTextBox else L.components.chatInputBar.expandTheTextBox,
                                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                        }

                    // 2. Attachments Preview (if any)
                    if (attachments.isNotEmpty() || isUploadingAttachment) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 6.dp, vertical = 4.dp)
                                .horizontalScroll(rememberScrollState()),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (isUploadingAttachment) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.background,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(14.dp),
                                            strokeWidth = 2.dp,
                                            color = windowColors.primary
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = L.components.chatInputBar.preparingAttachment,
                                            fontSize = 11.5.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }

                            for (att in attachments) {
                                val isImg = isImageAttachment(att)
                                val copyProgress = attachmentProgress[att.id]

                                val imgSource = remember(att) {
                                    when {
                                        !att.localUri.isNullOrBlank() -> att.localUri
                                        !att.url.isNullOrBlank() -> att.url
                                        att.path.isNotBlank() -> if (att.path.startsWith("file://") || att.path.startsWith("http")) att.path else "file://${att.path}"
                                        else -> null
                                    }
                                }

                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.background,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        // Clickable preview + name container
                                        Row(
                                            modifier = Modifier
                                                .clickable(role = Role.Button, onClickLabel = L.common.open) {
                                                    if (att.reference && !isImg) {
                                                        // a file on the agent's machine: opened like any file link (encoded, the handler decodes);
                                                        // still copying: nothing to open yet
                                                        if (att.path.isNotBlank()) fileLinkHandler.onOpenFile(java.net.URLEncoder.encode(att.path, "UTF-8"))
                                                        return@clickable
                                                    }
                                                    val ext = (att.name.ifBlank { att.path }).substringAfterLast('.', "").lowercase()
                                                    val isText = att.mimeType?.startsWith("text/") == true ||
                                                            att.mimeType?.contains("json") == true ||
                                                            att.mimeType?.contains("javascript") == true ||
                                                            att.mimeType?.contains("xml") == true ||
                                                            att.mimeType?.contains("yaml") == true ||
                                                            att.mimeType?.contains("toml") == true ||
                                                            ext in listOf("txt", "md", "markdown", "kt", "kts", "java", "py", "js", "ts", "jsx", "tsx", "html", "css", "json", "xml", "yaml", "yml", "toml", "sh", "bash", "c", "cpp", "h", "hpp", "rs", "go", "sql", "gradle", "properties", "conf", "ini", "log", "env")
                                                    if (isImg && imgSource != null) {
                                                        previewImageUrl = imgSource
                                                    } else if (isText) {
                                                        val targetPath = when {
                                                            att.path.isNotBlank() -> att.path
                                                            !att.localUri.isNullOrBlank() -> att.localUri
                                                            else -> att.name
                                                        }
                                                        fileLinkHandler.onOpenFile(targetPath)
                                                    } else {
                                                        try {
                                                            val uri = when {
                                                                !att.url.isNullOrBlank() && (att.url.startsWith("content://") || att.url.startsWith("file://")) -> Uri.parse(att.url)
                                                                att.path.isNotBlank() && File(att.path).exists() -> {
                                                                    val file = File(att.path)
                                                                    androidx.core.content.FileProvider.getUriForFile(
                                                                        context,
                                                                        "${context.packageName}.fileprovider",
                                                                        file
                                                                    )
                                                                }
                                                                !att.url.isNullOrBlank() -> Uri.parse(att.url)
                                                                else -> null
                                                            }
                                                            if (uri != null) {
                                                                val intent = Intent(Intent.ACTION_VIEW).apply {
                                                                    setDataAndType(uri, att.mimeType ?: "*/*")
                                                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                                }
                                                                context.startActivity(Intent.createChooser(intent, L.components.chatInputBar.openName(att.name)))
                                                            } else {
                                                                Toast.makeText(context, att.name, Toast.LENGTH_SHORT).show()
                                                            }
                                                        } catch (e: Exception) {
                                                            Toast.makeText(context, L.components.chatInputBar.cannotOpenMessage(e.message), Toast.LENGTH_SHORT).show()
                                                        }
                                                    }
                                                }
                                                .padding(start = 5.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            if (isImg && imgSource != null) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(36.dp)
                                                        .clip(RoundedCornerShape(8.dp))
                                                ) {
                                                    AsyncImage(
                                                        model = imgSource,
                                                        contentDescription = null,
                                                        contentScale = ContentScale.Crop,
                                                        modifier = Modifier.fillMaxSize()
                                                    )
                                                }
                                            } else if (att.isAudio) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Mic,
                                                    contentDescription = null,
                                                    tint = windowColors.primary,
                                                    modifier = Modifier.size(20.dp).padding(start = 4.dp)
                                                )
                                            } else {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Outlined.InsertDriveFile,
                                                    contentDescription = null,
                                                    tint = windowColors.primary,
                                                    modifier = Modifier.size(20.dp).padding(start = 4.dp)
                                                )
                                            }
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Column(modifier = Modifier.widthIn(max = 130.dp)) {
                                                Text(
                                                    text = att.name,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                // a file sent by path: its size, or how far its copy to the agent's machine is
                                                if (copyProgress != null) {
                                                    Text(
                                                        text = "Copying ${(copyProgress * 100).toInt()}%",
                                                        fontSize = 10.5.sp,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 1
                                                    )
                                                    LinearProgressIndicator(
                                                        progress = { copyProgress },
                                                        modifier = Modifier
                                                            .width(110.dp)
                                                            .padding(top = 2.dp)
                                                            .height(3.dp)
                                                            .clip(RoundedCornerShape(2.dp)),
                                                        color = windowColors.primary
                                                    )
                                                } else if (att.reference && att.size > 0) {
                                                    Text(
                                                        text = ai.antigem.data.files.FileKinds.formatSize(att.size),
                                                        fontSize = 10.5.sp,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 1
                                                    )
                                                }
                                            }
                                        }

                                        Spacer(modifier = Modifier.width(2.dp))
                                        IconButton(
                                            onClick = { onRemoveAttachment(att.id) },
                                            modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(24.dp).padding(end = 4.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.Close,
                                                contentDescription = L.components.a11y.removeName(att.name),
                                                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                                                modifier = Modifier.size(13.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // a text-only model gets no image: OpenCode tells it the file could not be read. Sending stays allowed.
                    if (selectedModel.supportsImages == false && attachments.any { isImageAttachment(it) }) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 6.dp)
                                .a11yMinTouchTarget(LocalTalkBackOn.current)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(role = Role.Button, onClickLabel = L.components.chatInputBar.switchModel, onClick = onOpenModelSelector)
                                .padding(horizontal = 4.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.ImageNotSupported,
                                contentDescription = null,
                                tint = windowColors.primary,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = L.components.chatInputBar.displaynameCantReadImagesSoIt(selectedModel.displayName),
                                fontSize = 11.5.sp,
                                lineHeight = 15.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    val actionSize = if (chatComposer) Modifier.a11yMinTouchTarget(talkBackOn).size(40.dp)
                        else Modifier.size(36.dp)
                    val modelPicker: @Composable (Modifier) -> Unit = { modelModifier ->
                        Surface(
                            modifier = modelModifier,
                            onClick = {
                                focusManager.clearFocus(force = true)
                                keyboardController?.hide()
                                onOpenModelSelector()
                            },
                            shape = pillShape,
                            color = pillBackground,
                            border = if (chatComposer) harnessBorder() else BorderStroke(
                                1.dp,
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                            )
                        ) {
                            Row(
                                modifier = if (chatComposer) Modifier.heightIn(min = 40.dp)
                                    .padding(horizontal = 8.dp, vertical = 2.dp)
                                else Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.AutoAwesome,
                                    contentDescription = null,
                                    tint = if (chatComposer) MaterialTheme.colorScheme.onSurfaceVariant else familyColor,
                                    modifier = Modifier.size(if (chatComposer) 15.dp else 13.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = selectedModel.displayName,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )

                                // 5h/7d share left or USD balance badge right beside the model name before the chevron
                                val left = quota?.pillRemaining
                                val pctText = quota?.pillText
                                if (pctText != null) {
                                    Spacer(modifier = Modifier.width(4.dp))
                                    // same colour as the model picker's meter for % limits, green for USD balance
                                    val badgeColor = if (left != null) {
                                        ai.antigem.ui.models.quotaLeftColor(left, windowColors)
                                    } else windowColors.success
                                    val badgeBackground = badgeColor.copy(alpha = 0.15f).compositeOver(pillBackground)
                                    val badgeText = when {
                                        !chatComposer -> pctText
                                        quota?.pillTextOverride != null -> pctText
                                        else -> L.components.a11y.quotaLeft(pctText)
                                    }
                                    Box(
                                        modifier = Modifier
                                            .then(if (chatComposer) Modifier.widthIn(max = 72.dp) else Modifier)
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(badgeBackground)
                                            // TalkBack: "48.8% left" / "75% left this week" instead of "7 d 75%"
                                            .clearAndSetSemantics {
                                                contentDescription = if (quota?.pillIsWeekly == true) L.components.a11y.quotaLeftWeekly(pctText) else L.components.a11y.quotaLeft(pctText)
                                            }
                                            .padding(horizontal = 4.dp, vertical = 1.dp)
                                    ) {
                                        Text(
                                            text = if (quota?.pillIsWeekly == true) "7d $badgeText" else badgeText,
                                            fontSize = 9.5.sp,
                                            maxLines = if (chatComposer) 1 else Int.MAX_VALUE,
                                            overflow = if (chatComposer) TextOverflow.Ellipsis else TextOverflow.Clip,
                                            fontWeight = FontWeight.Bold,
                                            color = if (chatComposer) badgeColor.readableAccentOn(badgeBackground) else badgeColor
                                        )
                                    }
                                }

                                if (showModelArrow) {
                                    Spacer(modifier = Modifier.width(2.dp))
                                    Icon(
                                        imageVector = Icons.Default.KeyboardArrowDown,
                                        contentDescription = L.components.chatInputBar.switchModel,
                                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = if (chatComposer) 0.75f else 0.5f),
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        }
                    }
                    val primaryAction: @Composable () -> Unit = {
                        // Action Button (Send / Stop / Voice Recorder). While the agent works, a typed message is
                        // sent (it is queued, or injected by Claude); Stop shows when the box is empty.
                        val showStop = isStreaming && !canSend
                        if (showStop || canSend) {
                            // can't send yet (signed out, offline, attachments loading): the same faint circle as the inactive
                            // Send, so the arrow (textSecondary) stays visible; it used to be textSecondary on textSecondary
                            val sendBlocked = !isAuth || !isOnline || attachmentsBusy
                            // the agent is working and there is something to send: tapping queues it instead of
                            // sending at once, so the button turns amber with the Queue Send icon
                            val queuedSend = !showStop && canSend && (isStreaming || isBackgroundActive) && !sendBlocked
                            val queuedAmber = Color(0xFFF59E0B)
                            val actionColor = when {
                                showStop -> if (chatComposer) windowColors.danger else windowColors.primary
                                sendBlocked -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                                queuedSend -> queuedAmber
                                isBackgroundActive -> windowColors.warning
                                else -> windowColors.primary
                            }
                            val sendStateDesc = if (showStop) null else when {
                                !isAuth -> L.common.needsSignIn
                                attachmentsBusy -> L.components.chatInputBar.preparingAttachment
                                !isOnline -> offlineMessage
                                else -> null
                            }
                            Surface(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    if (showStop) {
                                        onStopStreaming()
                                        return@Surface
                                    }
                                    val trimmed = textFieldState.text.toString().trim()
                                    if (!isAuth) {
                                        Toast.makeText(context, L.components.chatInputBar.pleaseSignInFirstToSend, Toast.LENGTH_SHORT).show()
                                        return@Surface
                                    }
                                    if (attachmentsBusy) {
                                        Toast.makeText(context, L.components.chatInputBar.waitUntilTheAttachmentsAreReady, Toast.LENGTH_SHORT).show()
                                        return@Surface
                                    }
                                    if (!isOnline) {
                                        Toast.makeText(context, offlineMessage, Toast.LENGTH_SHORT).show()
                                        return@Surface
                                    }
                                    if (isLiveDictating) {
                                        stopLiveDictation()
                                    }
                                    onSendMessage(trimmed)
                                    textFieldState.clearText()
                                },
                                shape = CircleShape,
                                color = actionColor,
                                modifier = actionSize
                                    .semantics {
                                        // one label on the persistent button: the icons inside AnimatedContent come and go
                                        contentDescription = when {
                                            showStop -> L.common.stop
                                            queuedSend -> "Queue message"
                                            else -> L.common.send
                                        }
                                        if (sendStateDesc != null) stateDescription = sendStateDesc
                                    }
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    AnimatedContent(
                                        targetState = when { showStop -> "stop"; queuedSend -> "queue"; else -> "send" },
                                        transitionSpec = {
                                            (fadeIn(tween(160)) + scaleIn(tween(160), initialScale = 0.82f))
                                                .togetherWith(fadeOut(tween(160)) + scaleOut(tween(160), targetScale = 0.82f))
                                        },
                                        contentAlignment = Alignment.Center,
                                        label = "sendStop"
                                    ) { mode ->
                                        Icon(
                                            imageVector = when (mode) {
                                                "stop" -> Icons.Default.Stop
                                                "queue" -> Icons.Outlined.ScheduleSend
                                                else -> Icons.Default.ArrowUpward
                                            },
                                            contentDescription = null,
                                            tint = when {
                                                chatComposer && (mode == "stop" || !sendBlocked) -> Color.White.readableAccentOn(actionColor)
                                                mode == "stop" -> Color.White
                                                sendBlocked -> windowColors.textSecondary
                                                mode == "queue" -> Color(0xFF1F1300)
                                                isBackgroundActive -> windowColors.onBackground
                                                else -> Color.White
                                            },
                                            modifier = Modifier.size(if (mode == "stop") 18.dp else 19.dp)
                                        )
                                    }
                                }
                            }
                        } else if (!voiceEnabled || !voiceNotesEnabled) {
                            // no voice notes for this agent: an inactive Send until something is typed
                            Surface(
                                onClick = {},
                                enabled = false,
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
                                modifier = actionSize
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.ArrowUpward,
                                        contentDescription = L.common.send,
                                        tint = windowColors.textSecondary,
                                        modifier = Modifier.size(19.dp)
                                    )
                                }
                            }
                        } else {
                            // Claude-style Microphone Voice Recorder Button
                            val voiceBgColor = windowColors.onBackground
                            val voiceIconColor = if (chatComposer) Color.White.readableAccentOn(voiceBgColor) else windowColors.background

                            Surface(
                                onClick = {
                                    if (voiceNotesAsText) {
                                        startAutoTranscribe()
                                    } else {
                                        recordMode = AudioRecordMode.VOICE_NOTE
                                        triggerMicClick()
                                    }
                                },
                                shape = CircleShape,
                                color = voiceBgColor,
                                shadowElevation = 1.dp,
                                modifier = actionSize
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Rounded.Mic,
                                        contentDescription = if (voiceNotesAsText) L.components.chatInputBar.recordAndTranscribe else L.components.chatInputBar.recordVoiceNote,
                                        tint = voiceIconColor,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                    if (chatComposer) {
                        ComposerActions(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
                            if (showAttach) ComposerShortcut(
                                Icons.Outlined.AttachFile, L.components.chatInputBar.addAttachments,
                                composerSurfaceColor, onAttachClick
                            )
                            if (onToggleComposerLock != null) ComposerShortcut(
                                if (composerLocked) Icons.Outlined.Lock else Icons.Outlined.LockOpen,
                                if (composerLocked) L.components.chatInputBar.composerLocked
                                else L.components.chatInputBar.composerUnlocked,
                                composerSurfaceColor, onToggleComposerLock, composerLocked
                            )
                            modelPicker(Modifier.layoutId("model").a11yMinTouchTarget(talkBackOn))
                            if (onToggleSlashCommands != null) ComposerShortcut(
                                Icons.Outlined.Terminal,
                                if (slashCommandsOpen) L.chat.slashCommandOverlay.closeCommands
                                else L.chat.slashCommandOverlay.openCommands,
                                composerSurfaceColor, {
                                    focusManager.clearFocus(force = true)
                                    keyboardController?.hide()
                                    onToggleSlashCommands()
                                }, slashCommandsOpen
                            )
                            if (onShowArtifacts != null && artifactsCount > 0) ComposerShortcut(
                                Icons.Outlined.Layers, L.components.a11y.viewArtifacts(artifactsCount),
                                composerSurfaceColor, onShowArtifacts, count = artifactsCount
                            )
                            if (onStartVoiceCall != null && !isRecordingAudio && !isLiveDictating) ComposerShortcut(
                                Icons.Rounded.HeadsetMic,
                                if (voiceCallActive) L.components.chatInputBar.openVoiceCall
                                else L.components.chatInputBar.startVoiceCall,
                                composerSurfaceColor, onStartVoiceCall, voiceCallActive
                            )
                            if (voiceEnabled && !isStreaming && !isRecordingAudio) ComposerShortcut(
                                Icons.Rounded.GraphicEq,
                                if (isLiveDictating) L.components.chatInputBar.stopDictation
                                else L.components.chatInputBar.liveDictation,
                                composerSurfaceColor, {
                                    if (isLiveDictating) stopLiveDictation() else startLiveDictation()
                                }, isLiveDictating
                            )
                            primaryAction()
                        }
                    } else Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (showAttach) Surface(
                            onClick = onAttachClick,
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.background,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
                            modifier = Modifier.size(34.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Outlined.Add, L.components.chatInputBar.addAttachments,
                                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            modelPicker(Modifier.weight(1f, fill = false))
                            if (onToggleSlashCommands != null) {
                                val commandLabel = if (slashCommandsOpen) L.chat.slashCommandOverlay.closeCommands
                                    else L.chat.slashCommandOverlay.openCommands
                                Surface(
                                    onClick = {
                                        focusManager.clearFocus(force = true)
                                        keyboardController?.hide()
                                        onToggleSlashCommands()
                                    },
                                    modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current)
                                        .size(width = 34.dp, height = 32.dp)
                                        .semantics { contentDescription = commandLabel },
                                    shape = pillShape,
                                    color = if (slashCommandsOpen) MaterialTheme.colorScheme.secondaryContainer
                                        else pillBackground,
                                    border = actionPillBorder
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            "/",
                                            modifier = Modifier.clearAndSetSemantics {},
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = pillWeight,
                                            color = if (slashCommandsOpen) MaterialTheme.colorScheme.onSecondaryContainer
                                                else MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                            }
                            if (onShowArtifacts != null && artifactsCount > 0) {
                                Surface(
                                    onClick = onShowArtifacts,
                                    modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current)
                                        .semantics { contentDescription = L.components.a11y.viewArtifacts(artifactsCount) },
                                    shape = pillShape,
                                    color = pillBackground,
                                    border = actionPillBorder
                                ) {
                                    Row(
                                        modifier = Modifier.height(32.dp).padding(horizontal = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Layers,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = "$artifactsCount",
                                            fontSize = 11.sp,
                                            fontWeight = pillWeight,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                            }

                            // Live voice call with the agent (Antigravity voice mode); also while the agent works
                            if (onStartVoiceCall != null && !isRecordingAudio && !isLiveDictating) {
                                Surface(
                                    onClick = onStartVoiceCall,
                                    shape = CircleShape,
                                    color = if (voiceCallActive) windowColors.info else MaterialTheme.colorScheme.background,
                                    border = BorderStroke(
                                        1.dp,
                                        if (voiceCallActive) windowColors.info else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                                    ),
                                    modifier = Modifier
                                        .a11yMinTouchTarget(talkBackOn)
                                        .size(34.dp)
                                        .then(if (voiceCallActive) Modifier.semantics { stateDescription = L.common.active } else Modifier)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Rounded.HeadsetMic,
                                            contentDescription = if (voiceCallActive) L.components.chatInputBar.openVoiceCall else L.components.chatInputBar.startVoiceCall,
                                            tint = if (voiceCallActive) Color.White else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }

                            // Dedicated Speech-to-Text Live Dictation Button (AGY Hub)
                            if (voiceEnabled && !isStreaming && !isRecordingAudio) {
                                Surface(
                                    onClick = {
                                        if (isLiveDictating) {
                                            stopLiveDictation()
                                        } else {
                                            startLiveDictation()
                                        }
                                    },
                                    shape = CircleShape,
                                    color = if (isLiveDictating) windowColors.info.copy(alpha = 0.15f) else MaterialTheme.colorScheme.background,
                                    border = BorderStroke(
                                        1.dp,
                                        if (isLiveDictating) windowColors.info.copy(alpha = 0.5f) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                                    ),
                                    modifier = Modifier
                                        .a11yMinTouchTarget(talkBackOn)
                                        .size(34.dp)
                                        .then(if (isLiveDictating) Modifier.semantics { stateDescription = L.common.active } else Modifier)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Rounded.GraphicEq,
                                            contentDescription = if (isLiveDictating) L.components.chatInputBar.stopDictation else L.components.chatInputBar.liveDictation,
                                            tint = if (isLiveDictating) windowColors.info else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                        primaryAction()
                    }
                }
            }
        }
    }
}
}

@Composable
private fun ComposerShortcut(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    surface: Color,
    onClick: () -> Unit,
    active: Boolean = false,
    count: Int? = null
) {
    val scheme = MaterialTheme.colorScheme
    val neutral = scheme.onSurface.readableAccentOn(surface)
    val accent = scheme.primary.readableAccentOn(surface)
    val fill = if (active) accent.copy(alpha = 0.18f).compositeOver(surface)
        else neutral.copy(alpha = 0.09f).compositeOver(surface)
    val ink = (if (active) accent else neutral).readableAccentOn(fill)
    Surface(
        onClick = onClick,
        modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current)
            .then(if (count == null) Modifier.size(40.dp) else Modifier.heightIn(min = 40.dp))
            .semantics {
                contentDescription = label
                if (active) stateDescription = L.common.active
            },
        shape = RoundedCornerShape(13.dp),
        color = fill,
        border = BorderStroke(1.dp, ink.copy(alpha = if (active) 0.65f else 0.19f)),
        shadowElevation = 1.dp
    ) {
        Row(
            modifier = if (count == null) Modifier else Modifier.padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
            if (count != null) {
                Spacer(Modifier.width(4.dp))
                Text(
                    text = count.toString(),
                    modifier = Modifier.clearAndSetSemantics {}
                        .background(ink.copy(alpha = 0.12f), CircleShape)
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                    maxLines = 1,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = ink
                )
            }
        }
    }
}

// Measure shortcuts first, including the scaled count and accessibility targets.
// When a single line would squeeze the picker, end the first line with it.
@Composable
private fun ComposerActions(modifier: Modifier, content: @Composable () -> Unit) {
    Layout(content = content, modifier = modifier) { children, constraints ->
        val width = constraints.maxWidth
        val gap = 6.dp.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val picker = children.indexOfFirst { it.layoutId == "model" }
        val items = children.mapIndexed { i, child ->
            if (i == picker) null else child.measure(loose)
        }.toMutableList()
        val remaining = width - items.sumOf { it?.width ?: 0 } - gap * items.lastIndex
        val leading = items.take(picker).sumOf { requireNotNull(it).width + gap }
        val minimum = 156.dp.roundToPx()
        val split = remaining < minimum
        val pickerWidth = when {
            !split -> remaining
            width - leading >= minimum -> width - leading
            else -> width
        }
        items[picker] = children[picker].measure(loose.copy(minWidth = pickerWidth, maxWidth = pickerWidth))
        val buttons = items.requireNoNulls()
        val x = IntArray(buttons.size)
        val y = IntArray(buttons.size)
        var top = 0
        var start = 0
        while (start < buttons.size) {
            var end = start
            var used = 0
            var height = 0
            while (end < buttons.size) {
                val button = buttons[end]
                val next = used + (if (end == start) 0 else gap) + button.width
                if (next > width) break
                x[end] = next - button.width
                used = next
                height = maxOf(height, button.height)
                end++
            }
            for (i in start until end) {
                if (end == buttons.size) x[i] += width - used
                y[i] = top + (height - buttons[i].height) / 2
            }
            top += height + gap
            start = end
        }
        layout(width, top - gap) {
            buttons.forEachIndexed { i, button -> button.placeRelative(x[i], y[i]) }
        }
    }
}

enum class AudioRecordMode { VOICE_NOTE, TRANSCRIBE, LIVE_DICTATION }

/** An attachment shown and sent as a picture; an image sent only by path (too big to shrink, TIFF, …) counts as a file. */
private fun isImageAttachment(att: ChatAttachment): Boolean =
    !(att.reference && att.base64.isNullOrBlank()) && (
        att.isImage || att.name.endsWith(".jpg", true) || att.name.endsWith(".png", true) ||
            att.name.endsWith(".jpeg", true) || att.name.endsWith(".webp", true) ||
            att.name.endsWith(".gif", true) || att.mimeType?.startsWith("image/") == true
        )
