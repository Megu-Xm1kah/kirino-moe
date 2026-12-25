package ai.antigem.companion.mascot

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

/** Cozy procedural sound cues for Gemini Chan interactions. */
enum class MascotSfx {
    TAP,
    OPEN_APP,
    BOUNCE,
    PET_SPARKLE,
    HAPPY_CHIME,
    GIGGLE,
    PICKUP,
    WHOOSH,
    BONK_STUN,
    ANGRY_HMPH,
    LAND_SOFT,
}

/**
 * Pure gate deciding whether a mascot sound effect should play.
 * Suppresses audio whenever sound effects are disabled, quiet mode or quiet hours are active,
 * or the device ringer is silent/vibrate.
 */
internal fun shouldPlayMascotSfx(
    soundEnabled: Boolean,
    quietMode: Boolean,
    inQuietHours: Boolean,
    ringerNormal: Boolean,
): Boolean = soundEnabled && !quietMode && !inQuietHours && ringerNormal

/**
 * Lightweight, zero-asset procedural chiptune/celesta sound engine for Gemini Chan.
 *
 * Synthesizes soft mono 16-bit PCM chimes on [Dispatchers.Default] with smooth attack/decay
 * envelopes and low cozy gain. All Android audio calls are guarded with [runCatching] and
 * debounced so rapid wall bounces never spam `AudioTrack` instances or crash headless tests.
 */
object MascotSoundEffects {
    private const val SAMPLE_RATE = 22_050
    private const val DEBOUNCE_MS = 80L
    private const val COZY_GAIN = 0.20f

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile
    private var lastPlayedAtMs: Long = 0L

    fun play(context: Context, sfx: MascotSfx) {
        val app = context.applicationContext
        val settings = MascotPreferences.read(app)
        val inQuietHours = isWithinQuietHours(
            hourOfDay = Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
            enabled = settings.quietHoursEnabled,
            startHour = settings.quietStartHour,
            endHour = settings.quietEndHour,
        )
        val ringerNormal = runCatching {
            val am = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            am?.ringerMode == AudioManager.RINGER_MODE_NORMAL
        }.getOrDefault(false)

        if (!shouldPlayMascotSfx(settings.soundEffectsEnabled, settings.quiet, inQuietHours, ringerNormal)) {
            return
        }

        val now = runCatching { SystemClock.uptimeMillis() }.getOrElse { System.currentTimeMillis() }
        if (now - lastPlayedAtMs < DEBOUNCE_MS) return
        lastPlayedAtMs = now

        scope.launch {
            runCatching {
                val pcm = synthesize(sfx)
                playPcm(pcm)
            }
        }
    }

    private fun synthesize(sfx: MascotSfx): ShortArray = when (sfx) {
        MascotSfx.TAP -> renderNotes(
            listOf(
                ToneSpec(freqStart = 1046.5f, freqEnd = 1318.5f, durationMs = 70),
            ),
        )
        MascotSfx.OPEN_APP -> renderNotes(
            listOf(
                ToneSpec(freqStart = 523.25f, freqEnd = 523.25f, durationMs = 65),
                ToneSpec(freqStart = 783.99f, freqEnd = 783.99f, durationMs = 85),
            ),
        )
        MascotSfx.BOUNCE -> renderNotes(
            listOf(
                ToneSpec(freqStart = 280f, freqEnd = 460f, durationMs = 90),
            ),
        )
        MascotSfx.PET_SPARKLE -> renderNotes(
            listOf(
                ToneSpec(freqStart = 659.25f, freqEnd = 659.25f, durationMs = 65),
                ToneSpec(freqStart = 830.61f, freqEnd = 830.61f, durationMs = 65),
                ToneSpec(freqStart = 987.77f, freqEnd = 987.77f, durationMs = 90),
            ),
        )
        MascotSfx.HAPPY_CHIME -> renderNotes(
            listOf(
                ToneSpec(freqStart = 1046.5f, freqEnd = 1046.5f, durationMs = 70),
                ToneSpec(freqStart = 1318.5f, freqEnd = 1318.5f, durationMs = 70),
                ToneSpec(freqStart = 1567.98f, freqEnd = 1567.98f, durationMs = 110),
            ),
        )
        MascotSfx.GIGGLE -> renderNotes(
            listOf(
                ToneSpec(freqStart = 880f, freqEnd = 987.77f, durationMs = 55),
                ToneSpec(freqStart = 1046.5f, freqEnd = 1174.66f, durationMs = 55),
                ToneSpec(freqStart = 880f, freqEnd = 1046.5f, durationMs = 75),
            ),
        )
        MascotSfx.PICKUP -> renderNotes(
            listOf(
                ToneSpec(freqStart = 520f, freqEnd = 840f, durationMs = 65),
            ),
        )
        MascotSfx.WHOOSH -> renderNotes(
            listOf(
                ToneSpec(freqStart = 340f, freqEnd = 920f, durationMs = 75),
                ToneSpec(freqStart = 920f, freqEnd = 420f, durationMs = 75),
            ),
        )
        MascotSfx.BONK_STUN -> renderNotes(
            listOf(
                ToneSpec(freqStart = 250f, freqEnd = 130f, durationMs = 80),
                ToneSpec(freqStart = 1174.66f, freqEnd = 1479.98f, durationMs = 65),
                ToneSpec(freqStart = 1318.51f, freqEnd = 1046.5f, durationMs = 75),
            ),
        )
        MascotSfx.ANGRY_HMPH -> renderNotes(
            listOf(
                ToneSpec(freqStart = 440f, freqEnd = 330f, durationMs = 75),
                ToneSpec(freqStart = 310f, freqEnd = 220f, durationMs = 90),
            ),
        )
        MascotSfx.LAND_SOFT -> renderNotes(
            listOf(
                ToneSpec(freqStart = 320f, freqEnd = 200f, durationMs = 55),
            ),
        )
    }

    private data class ToneSpec(
        val freqStart: Float,
        val freqEnd: Float,
        val durationMs: Int,
    )

    private fun renderNotes(notes: List<ToneSpec>): ShortArray {
        val totalSamples = notes.sumOf { (SAMPLE_RATE * it.durationMs) / 1000 }.coerceAtLeast(1)
        val out = ShortArray(totalSamples)
        var offset = 0
        for (note in notes) {
            val count = ((SAMPLE_RATE * note.durationMs) / 1000).coerceAtLeast(1)
            val attack = (count * 0.12f).coerceAtLeast(1f)
            var phase = 0.0
            for (i in 0 until count) {
                if (offset + i >= out.size) break
                val progress = i.toFloat() / count.toFloat()
                val freq = note.freqStart + (note.freqEnd - note.freqStart) * progress
                phase += 2.0 * PI * freq / SAMPLE_RATE
                val sine = sin(phase)
                // Soft triangle harmonic blend for warm celesta/chiptune character.
                val tri = 1.0 - 4.0 * abs(((phase / (2.0 * PI)) % 1.0) - 0.5)
                val wave = 0.72 * sine + 0.28 * tri
                val env = if (i < attack) {
                    i / attack
                } else {
                    val decayProgress = (i - attack) / (count - attack).coerceAtLeast(1f)
                    (1f - decayProgress) * (1f - decayProgress)
                }
                val sample = (wave * env * COZY_GAIN * Short.MAX_VALUE).roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                out[offset + i] = sample.toShort()
            }
            offset += count
        }
        return out
    }

    private suspend fun playPcm(pcm: ShortArray) {
        val bufferBytes = pcm.size * 2
        if (bufferBytes <= 0) return
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(bufferBytes)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        try {
            track.write(pcm, 0, pcm.size)
            track.play()
            val durationMs = ((pcm.size * 1000L) / SAMPLE_RATE) + 40L
            delay(durationMs)
        } finally {
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }
}
