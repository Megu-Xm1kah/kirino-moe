package ai.antigem.companion.mascot

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/**
 * One animation state of a mascot pack.
 *
 * [sheet] is always a safe basename inside the pack directory (no path separators),
 * pointing at a horizontal strip of [frames] frames of `frameWidth x frameHeight` pixels.
 */
data class MascotState(
    val name: String,
    val sheet: String,
    val frames: Int,
    val fps: Int,
    val loop: Boolean,
    val holdMs: Int? = null,
)

/**
 * Parsed and validated `manifest.json` (version 1) of a Gemini Chan mascot pack.
 *
 * The `idle` state is mandatory. All other states (including optional posture and interaction
 * states such as `peek`, `sit`, `pet`, `sleep`, `wave`, and `surprised`) are optional; any
 * undeclared state falls back to `idle` through [resolve] / [effectiveStateName].
 */
data class MascotManifest(
    val version: Int,
    val id: String,
    val frameWidth: Int,
    val frameHeight: Int,
    val anchorX: Int,
    val anchorY: Int,
    val states: Map<String, MascotState>,
) {
    /** Returns the state called [requested], or the `idle` state when it is not part of this pack. */
    fun resolve(requested: String): MascotState = states[requested] ?: states.getValue(IDLE_STATE)

    /** Name of the state that will actually play for [requested]. */
    fun effectiveStateName(requested: String): String = if (states.containsKey(requested)) requested else IDLE_STATE

    fun hasState(name: String): Boolean = states.containsKey(name)

    /** Missing impact poses leave the underlying reaction or resting state visible. */
    fun impactState(dizzy: Boolean, angry: Boolean): String? = when {
        angry && hasState(MascotStates.ANGRY) -> MascotStates.ANGRY
        dizzy && hasState(MascotStates.DIZZY) -> MascotStates.DIZZY
        else -> null
    }

    /** Pick once per interaction so recomposition keeps the same animation. */
    fun randomInteraction(): String =
        MascotStates.RANDOM_INTERACTIONS.filter(::hasState).randomOrNull() ?: IDLE_STATE

    /**
     * Sample validation cases (parse [raw] with [parse]):
     *
     * Valid: `{"version":1,"id":"gemini-chan","frameWidth":128,"frameHeight":128,"anchorX":64,
     * "anchorY":120,"states":{"idle":{"sheet":"idle.png","frames":4,"fps":8,"loop":true},
     * "drag":{"sheet":"drag.png","frames":4,"fps":8,"loop":true},
     * "landing":{"sheet":"landing.png","frames":4,"fps":10,"loop":false}}}`
     *
     * Valid (missing state falls back to idle): the same manifest with only `idle`; `resolve("drag")`
     * returns the idle state.
     *
     * Rejected:
     * - `"version":2` -> [MascotManifestErrorCode.UNSUPPORTED_VERSION]
     * - missing `states.idle` -> [MascotManifestErrorCode.MISSING_IDLE_STATE]
     * - `"sheet":"../idle.png"` or `"sheet":"a/b.png"` -> [MascotManifestErrorCode.UNSAFE_SHEET_NAME]
     * - `"sheet":"idle.jpg"` -> [MascotManifestErrorCode.UNSAFE_SHEET_NAME]
     * - `"frames":0` -> [MascotManifestErrorCode.INVALID_FRAMES]
     * - `"fps":0` or `"fps":1000` -> [MascotManifestErrorCode.INVALID_FPS]
     * - `"anchorY":129` (anchor outside the frame) -> [MascotManifestErrorCode.INVALID_ANCHOR_Y]
     * - `"frameWidth":0` -> [MascotManifestErrorCode.INVALID_FRAME_WIDTH]
     * - `"loop":"true"` (string instead of boolean) -> [MascotManifestErrorCode.INVALID_LOOP]
     * - malformed JSON -> [MascotManifestErrorCode.INVALID_JSON]
     */
    companion object {
        const val CURRENT_VERSION = 1
        const val MANIFEST_FILE = "manifest.json"
        const val IDLE_STATE = "idle"

        const val MIN_FRAME_SIZE = 1
        const val MAX_FRAME_SIZE = 4096
        const val MAX_STRIP_WIDTH = 16384
        const val MAX_FRAMES = 256
        const val MIN_FPS = 1
        const val MAX_FPS = 120
        const val MAX_STATES = 64
        const val MAX_ID_LENGTH = 64
        const val MAX_STATE_NAME_LENGTH = 32
        const val MAX_SHEET_NAME_LENGTH = 255
        const val MAX_MANIFEST_BYTES = 64 * 1024

        private val ID_PATTERN = Regex("^[a-z0-9][a-z0-9._-]*$")
        private val STATE_NAME_PATTERN = Regex("^[a-z][a-z0-9_-]*$")
        private val SHEET_NAME_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._-]*\\.png$")

        /** Parses and validates raw `manifest.json` text. Never throws for malformed input. */
        fun parse(raw: String): MascotManifestResult {
            val root = try {
                Json.parseToJsonElement(raw)
            } catch (t: Throwable) {
                return MascotManifestResult.Invalid(
                    listOf(
                        MascotManifestError(
                            MascotManifestErrorCode.INVALID_JSON,
                            "$",
                            "Manifest is not valid JSON: ${t.message ?: t.javaClass.simpleName}",
                        ),
                    ),
                )
            }
            return validate(root)
        }

        /** Validates an already parsed JSON element. Never throws for invalid shapes. */
        fun validate(root: JsonElement): MascotManifestResult {
            val obj = root as? JsonObject
                ?: return MascotManifestResult.Invalid(
                    listOf(MascotManifestError(MascotManifestErrorCode.NOT_AN_OBJECT, "$", "Manifest root must be a JSON object")),
                )
            val errors = mutableListOf<MascotManifestError>()

            val version = requiredInt(obj, "version", "$", errors)
            if (version != null && version != CURRENT_VERSION) {
                errors += MascotManifestError(
                    MascotManifestErrorCode.UNSUPPORTED_VERSION,
                    "$.version",
                    "Unsupported manifest version $version (expected $CURRENT_VERSION)",
                )
            }

            val id = requiredString(obj, "id", "$", errors)
            if (id != null) {
                if (id.isEmpty() || id.length > MAX_ID_LENGTH || !ID_PATTERN.matches(id)) {
                    errors += MascotManifestError(
                        MascotManifestErrorCode.INVALID_ID,
                        "$.id",
                        "id must match ${ID_PATTERN.pattern} and be at most $MAX_ID_LENGTH characters",
                    )
                }
            }

            val frameWidth = optionalIntInRange(
                obj, "frameWidth", "$", MIN_FRAME_SIZE, MAX_FRAME_SIZE,
                MascotManifestErrorCode.INVALID_FRAME_WIDTH, errors,
            )
            val frameHeight = optionalIntInRange(
                obj, "frameHeight", "$", MIN_FRAME_SIZE, MAX_FRAME_SIZE,
                MascotManifestErrorCode.INVALID_FRAME_HEIGHT, errors,
            )
            val anchorX = optionalIntInRange(
                obj, "anchorX", "$", 0, frameWidth ?: MAX_FRAME_SIZE,
                MascotManifestErrorCode.INVALID_ANCHOR_X, errors,
            )
            val anchorY = optionalIntInRange(
                obj, "anchorY", "$", 0, frameHeight ?: MAX_FRAME_SIZE,
                MascotManifestErrorCode.INVALID_ANCHOR_Y, errors,
            )

            val statesElem = obj["states"]
            val states = linkedMapOf<String, MascotState>()
            when {
                statesElem == null || statesElem is JsonNull -> {
                    errors += MascotManifestError(MascotManifestErrorCode.MISSING_STATES, "$.states", "states is required")
                }
                statesElem !is JsonObject -> {
                    errors += MascotManifestError(MascotManifestErrorCode.INVALID_STATES, "$.states", "states must be a JSON object")
                }
                statesElem.isEmpty() -> {
                    errors += MascotManifestError(MascotManifestErrorCode.MISSING_IDLE_STATE, "$.states", "states must declare the mandatory '$IDLE_STATE' state")
                }
                else -> {
                    if (statesElem.size > MAX_STATES) {
                        errors += MascotManifestError(
                            MascotManifestErrorCode.TOO_MANY_STATES,
                            "$.states",
                            "At most $MAX_STATES states are allowed",
                        )
                    }
                    for ((name, value) in statesElem) {
                        val path = "$.states.$name"
                        if (name.isEmpty() || name.length > MAX_STATE_NAME_LENGTH || !STATE_NAME_PATTERN.matches(name)) {
                            errors += MascotManifestError(
                                MascotManifestErrorCode.INVALID_STATE_NAME,
                                path,
                                "State name must match ${STATE_NAME_PATTERN.pattern} and be at most $MAX_STATE_NAME_LENGTH characters",
                            )
                        }
                        val state = parseState(name, value, path, frameWidth, errors)
                        if (state != null) states[name] = state
                    }
                    if (!statesElem.containsKey(IDLE_STATE)) {
                        errors += MascotManifestError(
                            MascotManifestErrorCode.MISSING_IDLE_STATE,
                            "$.states",
                            "states must declare the mandatory '$IDLE_STATE' state",
                        )
                    }
                }
            }

            if (errors.isNotEmpty()) return MascotManifestResult.Invalid(errors)
            return MascotManifestResult.Valid(
                MascotManifest(
                    version = version!!,
                    id = id!!,
                    frameWidth = frameWidth!!,
                    frameHeight = frameHeight!!,
                    anchorX = anchorX!!,
                    anchorY = anchorY!!,
                    states = states,
                ),
            )
        }

        private fun parseState(
            name: String,
            value: JsonElement,
            path: String,
            frameWidth: Int?,
            errors: MutableList<MascotManifestError>,
        ): MascotState? {
            val obj = value as? JsonObject
            if (obj == null) {
                errors += MascotManifestError(MascotManifestErrorCode.INVALID_STATE, path, "State must be a JSON object")
                return null
            }
            val before = errors.size

            val sheet = requiredString(obj, "sheet", path, errors)
            if (sheet != null) {
                if (sheet.length > MAX_SHEET_NAME_LENGTH || !isSafeSheetName(sheet)) {
                    errors += MascotManifestError(
                        MascotManifestErrorCode.UNSAFE_SHEET_NAME,
                        "$path.sheet",
                        "sheet must be a plain .png basename matching ${SHEET_NAME_PATTERN.pattern} (got \"$sheet\")",
                    )
                }
            }
            val frames = optionalIntInRange(
                obj, "frames", path, 1, MAX_FRAMES,
                MascotManifestErrorCode.INVALID_FRAMES, errors,
            )
            val fps = optionalIntInRange(
                obj, "fps", path, MIN_FPS, MAX_FPS,
                MascotManifestErrorCode.INVALID_FPS, errors,
            )
            val loop = requiredBoolean(obj, "loop", path, errors)
            val holdMs = (obj["holdMs"] as? JsonPrimitive)
                ?.takeIf { !it.isString }
                ?.intOrNull
                ?.takeIf { it > 0 }

            if (frames != null && frameWidth != null) {
                val stripWidth = frameWidth.toLong() * frames.toLong()
                if (stripWidth > MAX_STRIP_WIDTH) {
                    errors += MascotManifestError(
                        MascotManifestErrorCode.STRIP_TOO_WIDE,
                        "$path.frames",
                        "Sheet strip width ${frameWidth}x$frames exceeds $MAX_STRIP_WIDTH pixels",
                    )
                }
            }

            if (errors.size != before || sheet == null || frames == null || fps == null || loop == null) return null
            return MascotState(name = name, sheet = sheet, frames = frames, fps = fps, loop = loop, holdMs = holdMs)
        }

        /** True when [sheet] is a safe basename (no directory components, no traversal) ending in `.png`. */
        fun isSafeSheetName(sheet: String): Boolean {
            if (sheet.isEmpty() || sheet.length > MAX_SHEET_NAME_LENGTH) return false
            if (sheet.contains('/') || sheet.contains('\\') || sheet.contains('\u0000')) return false
            if (sheet == "." || sheet == ".." || sheet.contains("..")) return false
            return SHEET_NAME_PATTERN.matches(sheet)
        }

        private fun requiredString(
            obj: JsonObject,
            key: String,
            path: String,
            errors: MutableList<MascotManifestError>,
        ): String? {
            val elem = obj[key]
            if (elem == null || elem is JsonNull) {
                errors += MascotManifestError(MascotManifestErrorCode.MISSING_FIELD, "$path.$key", "$key is required")
                return null
            }
            val primitive = elem as? JsonPrimitive
            if (primitive == null || !primitive.isString) {
                errors += MascotManifestError(MascotManifestErrorCode.INVALID_FIELD_TYPE, "$path.$key", "$key must be a string")
                return null
            }
            return primitive.content
        }

        private fun requiredInt(
            obj: JsonObject,
            key: String,
            path: String,
            errors: MutableList<MascotManifestError>,
        ): Int? {
            val elem = obj[key]
            if (elem == null || elem is JsonNull) {
                errors += MascotManifestError(MascotManifestErrorCode.MISSING_FIELD, "$path.$key", "$key is required")
                return null
            }
            val primitive = elem as? JsonPrimitive
            if (primitive == null || primitive.isString) {
                errors += MascotManifestError(MascotManifestErrorCode.INVALID_FIELD_TYPE, "$path.$key", "$key must be an integer")
                return null
            }
            val value = primitive.intOrNull
            if (value == null) {
                errors += MascotManifestError(MascotManifestErrorCode.INVALID_FIELD_TYPE, "$path.$key", "$key must be an integer")
                return null
            }
            return value
        }

        private fun requiredBoolean(
            obj: JsonObject,
            key: String,
            path: String,
            errors: MutableList<MascotManifestError>,
        ): Boolean? {
            val elem = obj[key]
            if (elem == null || elem is JsonNull) {
                errors += MascotManifestError(MascotManifestErrorCode.MISSING_FIELD, "$path.$key", "$key is required")
                return null
            }
            val primitive = elem as? JsonPrimitive
            val value = if (primitive == null || primitive.isString) null else primitive.booleanOrNull
            if (value == null) {
                errors += MascotManifestError(MascotManifestErrorCode.INVALID_LOOP, "$path.$key", "$key must be a boolean")
                return null
            }
            return value
        }

        private fun optionalIntInRange(
            obj: JsonObject,
            key: String,
            path: String,
            min: Int,
            max: Int,
            code: MascotManifestErrorCode,
            errors: MutableList<MascotManifestError>,
        ): Int? {
            val elem = obj[key]
            val fieldPath = "$path.$key"
            if (elem == null || elem is JsonNull) {
                errors += MascotManifestError(MascotManifestErrorCode.MISSING_FIELD, fieldPath, "$key is required")
                return null
            }
            val primitive = elem as? JsonPrimitive
            val value = if (primitive == null || primitive.isString) null else primitive.intOrNull
            if (value == null) {
                errors += MascotManifestError(code, fieldPath, "$key must be an integer in $min..$max")
                return null
            }
            if (value < min || value > max) {
                errors += MascotManifestError(code, fieldPath, "$key=$value is outside the allowed range $min..$max")
                return null
            }
            return value
        }
    }
}

enum class MascotManifestErrorCode {
    INVALID_JSON,
    NOT_AN_OBJECT,
    MISSING_FIELD,
    INVALID_FIELD_TYPE,
    UNSUPPORTED_VERSION,
    INVALID_ID,
    INVALID_FRAME_WIDTH,
    INVALID_FRAME_HEIGHT,
    INVALID_ANCHOR_X,
    INVALID_ANCHOR_Y,
    MISSING_STATES,
    INVALID_STATES,
    TOO_MANY_STATES,
    INVALID_STATE_NAME,
    INVALID_STATE,
    MISSING_IDLE_STATE,
    UNSAFE_SHEET_NAME,
    INVALID_FRAMES,
    STRIP_TOO_WIDE,
    INVALID_FPS,
    INVALID_LOOP,
}

data class MascotManifestError(
    val code: MascotManifestErrorCode,
    val path: String,
    val message: String,
)

sealed interface MascotManifestResult {
    data class Valid(val manifest: MascotManifest) : MascotManifestResult
    data class Invalid(val errors: List<MascotManifestError>) : MascotManifestResult
}
