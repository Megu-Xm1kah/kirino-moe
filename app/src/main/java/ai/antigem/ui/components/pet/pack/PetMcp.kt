package ai.antigem.ui.components.pet.pack

import ai.antigem.data.local.LocalEnvironmentManager
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.ui.components.PetSession
import ai.antigem.ui.components.pet.PetKind
import ai.antigem.ui.components.pet.PetSettings
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * pet_mcp: lets a model make, change, preview, show, import, export and choose the floating pet (served by
 * AndroidLocalBridgeServer at /pet). Packs made here are normal dsh-Go-compatible pet packs (pack.json + sheets) and go
 * through the same checks and bake as a zip the user imports.
 */
object PetMcp {

    const val INSTRUCTIONS = "Controls Kirino's floating pet and makes picture pets (pet packs). Call pet_format once before making a pet: it " +
        "explains the states, reactions, moves and the ways to give pictures. pet_create builds a pack from pixel-art text grids, SVG, " +
        "PNG frames, a sprite sheet, a GIF or an APNG; read its coverage and warnings, look at the picture it returns (or pet_preview), fix " +
        "with pet_update, and show states live with pet_play. pet_import takes dsh-Go pet zips and Codex pets. Paths are absolute paths on this " +
        "phone (Kirino's home folder is readable), https links or data: URIs. Ask the user before pet_delete."

    private fun prop(type: String, description: String, enum: List<String>? = null) = JSONObject().apply {
        put("type", type); put("description", description)
        enum?.let { put("enum", JSONArray(it)) }
    }

    private fun tool(name: String, description: String, required: List<String> = emptyList(), vararg props: Pair<String, JSONObject>) = JSONObject().apply {
        put("name", name)
        put("description", description)
        put("inputSchema", JSONObject().apply {
            put("type", "object")
            put("properties", JSONObject().apply { props.forEach { (k, v) -> put(k, v) } })
            if (required.isNotEmpty()) put("required", JSONArray(required))
        })
    }

    private val idProp = "id" to prop("string", "Pack id (see pet_list)")
    private val buildProps = arrayOf(
        "name" to prop("string", "Shown name, e.g. Bun"),
        "author" to prop("string", "Who made it"),
        "license" to prop("string", "e.g. CC-BY-4.0, CC0-1.0, MIT"),
        "source" to prop("string", "https link to where it comes from"),
        "description" to prop("string", "One line about it"),
        "pixel_art" to prop("boolean", "true: drawn with sharp whole pixels (pixel grids, small PNGs); false: smooth art"),
        "palette" to prop("object", "Shared palette for pixels frames: {\"a\": \"#ff8800\", \"k\": \"#000000\"}; '.' and ' ' are see-through"),
        "fps" to prop("number", "Default frames per second for every animation (default 8)"),
        "width" to prop("number", "SVG frames: picture width in art px"),
        "height" to prop("number", "SVG frames: picture height in art px"),
        "scale" to prop("number", "SVG frames: picture px per art px (default 4)"),
        "animations" to prop("object", "name → frames. Each: {pixels: {frames: [[rows...]...], palette?}} | {svg: [\"<svg…>\"...]} | {png: [path...]} | " +
            "{sheet: {src, frameW, frameH, cols?, count?}} | {gif: path} | {apng: path}; plus fps or ms (number or per-frame list), loop (default true), " +
            "order (frame indices, e.g. [0,1,2,1]), scale (picture px per art px). Names that match a state/reaction/move are bound to it."),
        "states" to prop("object", "state → [animation names] (idle required). States: idle, thinking, working, juggling, sweeping, notification, attention, error, carrying, sleeping, waking"),
        "reactions" to prop("object", "tapLeft / tapRight / tickle / annoyed / drag → animation name or list"),
        "roam" to prop("object", "{anim, faces: left|right|front}: the walking animation and which way the art faces"),
        "tiers" to prop("object", "busy tiers: {working: [{min: 3, anim}, {min: 2, anim}, {min: 1, anim}]}"),
        "timings" to prop("object", "{minDisplay: {state: ms}, autoReturn: {state: ms}, playMs: {anim: ms}, wakeMs}"),
        "idlePool" to prop("object", "{anims: [{anim, ms, weight}]}: idle extras"),
        "bonus" to prop("object", "state → {anims: [...], chance: 0..1}: an intro clip when the state starts (chance 1 = always)"),
        "hitBoxes" to prop("object", "body boxes for touches (art px): {default, wide, sleeping, byAnim: {anim: box}}"),
        "contentBox" to prop("object", "the idle body box {x,y,w,h} in art px (default: measured from the idle picture)"),
        "anchor" to prop("object", "{x, baseline}: body centre and feet line (default: measured)"),
        "antigem" to prop("object", "Kirino extras: moves {dance, special, eat, wave, hop, spin, yawn, look, love, happy, surprised, dizzy, angry → anim}, " +
            "lines {hello, tap, work, done, waiting ({chat}), error, wake, grab, dance, eat, special, nap, bye, name → [texts]}, motion {bob, breathe, squash, tilt, spin, shadow, size}, " +
            "events {anim: [{frame, fx: hearts|sparkles|z, count, haptic: light|strong, say}]}, looks [{name, hue, sat, bright, contrast}], " +
            "emoji, tag, about, treat (emoji), special {name, emoji, anim, line}"),
        "apply" to prop("boolean", "Make it the pet now (pet_create default true)"),
        "preview" to prop("boolean", "Return a picture of the result (default true)")
    )

    fun tools(): JSONArray = JSONArray().apply {
        put(tool("pet_format", "How picture pets work: the pack format, states, reactions, Kirino's moves, the ways to give pictures, sizes and tips. Read it once before pet_create."))
        put(tool("pet_list", "The pets: the drawn ones and every picture pet pack (with memory, states it has, warnings), and which one is in use."))
        put(tool("pet_get", "One pack: its pack.json, what each state shows (own animation or which one it borrows), memory and warnings.", listOf("id"), idProp))
        put(tool("pet_create", "Make a picture pet from frames (pixel text, SVG, PNG, sheet, GIF, APNG). Checks it, prepares it for the phone, returns coverage, warnings and a picture of every animation.",
            listOf("animations"), "id" to prop("string", "Pack id (letters, digits, -). Same id again replaces it."), *buildProps))
        put(tool("pet_update", "Change a pack: give only what changes (animations add or replace, remove [names], states, reactions, antigem extras, name...).",
            listOf("id"), idProp, "remove" to prop("array", "Animation names to remove"), *buildProps))
        put(tool("pet_preview", "A picture of a pack's animations (one row each, its frames in order) to check the art.", listOf("id"), idProp,
            "anims" to prop("array", "Only these animations (default: all, up to 24)"),
            "frames" to prop("number", "Frames per row at most (default 10)")))
        put(tool("pet_play", "Shows something on the pet on screen for a while: a state (thinking, working, juggling, sweeping, notification, attention, error, sleeping, waking), " +
            "a reaction (tapLeft, tapRight, tickle, annoyed, drag), a move (dance, special, eat, wave...), or an animation by name.", listOf("what"),
            "what" to prop("string", "What to show"), "seconds" to prop("number", "How long (default 5)")))
        put(tool("pet_apply", "Use a pet: a pack id, or a drawn pet (gemmy, kitsu, frost, beep, mochi, cinder, mist, lotl). Turns the pet on.", listOf("id"), idProp))
        put(tool("pet_settings", "Read or change pet settings. Give only what changes. Picture pet look options apply to the pack in use (or pack).", emptyList(),
            "pack" to prop("string", "The pack whose look to change (default: the one in use)"),
            "size" to prop("number", "Pet size 0.6–1.6"), "opacity" to prop("number", "0.35–1"),
            "working_animation" to prop("string", "Picture pets while an agent works", listOf("full", "calm", "still")),
            "speech" to prop("boolean", "Speech bubbles"), "effects" to prop("boolean", "Hearts and sparkles"), "haptics" to prop("boolean", "Vibration"),
            "outside" to prop("boolean", "Also over other apps"), "go_still_after" to prop("number", "Seconds (0 = never)"),
            "nickname" to prop("string", "Picture pet's name"), "look" to prop("number", "0 = original, 1… = the pack's looks"),
            "hue" to prop("number", "Colour turn −180…180"), "saturation" to prop("number", "0–2"), "brightness" to prop("number", "−0.5–0.5"),
            "speed" to prop("number", "Animation speed 0.25–3"), "mirror" to prop("boolean", "Face the other way"), "pack_size" to prop("number", "Picture pet size on top of the pet size, 0.5–2")))
        put(tool("pet_import", "Import a pet zip: a dsh-Go pack (pack.json + sheets) or a Codex pet (pet.json + spritesheet).", listOf("src"),
            "src" to prop("string", "Absolute path on this phone, https link, or data: URI of the zip"), "apply" to prop("boolean", "Use it now (default false)")))
        put(tool("pet_export", "Save a pack as a zip (works here and in dsh-Go).", listOf("id"), idProp,
            "path" to prop("string", "Where to save (default: ~/pets/<id>.zip in Kirino's home folder)")))
        put(tool("pet_delete", "Delete a pack. Ask the user first.", listOf("id"), idProp))
        put(tool("pet_store_list", "The Pet Store: pets published on GitHub (AntiGem Pets and any repositories the user added), with whether each is installed or has an update.",
            emptyList(), "refresh" to prop("boolean", "Fetch the lists again (default true)"), "source" to prop("string", "Only this source (its key from the list)")))
        put(tool("pet_store_install", "Get (or update) a pet from the Pet Store; then pet_apply to use it.", listOf("id"),
            "id" to prop("string", "The pet's id in the store"), "source" to prop("string", "Its source key when several sources have that id"),
            "apply" to prop("boolean", "Use it right away (default false)")))
        put(tool("pet_store_add_source", "Add a GitHub repository (or an index.json link) as a Pet Store source. Ask the user first.", listOf("link"),
            "link" to prop("string", "e.g. https://github.com/user/repo or user/repo")))
    }

    private fun text(message: String) = JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", message)))
    private fun json(o: JSONObject) = text(o.toString(2))
    private fun error(message: String) = text(message).put("isError", true)
    private fun withImage(o: JSONObject, png: ByteArray?): JSONObject {
        val content = JSONArray().put(JSONObject().put("type", "text").put("text", o.toString(2)))
        if (png != null) content.put(JSONObject().put("type", "image").put("mimeType", "image/png").put("data", Base64.encodeToString(png, Base64.NO_WRAP)))
        return JSONObject().put("content", content)
    }

    suspend fun call(context: Context, name: String, args: JSONObject): JSONObject = try {
        PetPacks.init(context)
        when (name) {
            "pet_format" -> text(FORMAT)
            "pet_list" -> json(list(context))
            "pet_get" -> json(get(args.optString("id")))
            "pet_create" -> build(context, args, update = false)
            "pet_update" -> build(context, args, update = true)
            "pet_preview" -> {
                val id = args.optString("id")
                val anims = args.optJSONArray("anims")?.let { a -> (0 until a.length()).map { a.optString(it) } }
                val png = preview(id, anims, args.optInt("frames", 10).coerceIn(1, 24)) ?: return error("no pack \"$id\"")
                withImage(JSONObject().put("id", id).put("note", "One row per animation, frames left to right (repeats shown once)."), png)
            }
            "pet_play" -> {
                val what = args.optString("what").trim()
                if (what.isEmpty()) return error("what to show?")
                PackRemote.play(what, (args.optDouble("seconds", 5.0) * 1000).toLong())
                json(JSONObject().put("ok", true).put("shown_on", if (PackRemote.hasListeners) "the pet on screen" else "nothing: no pet is on screen now (open Kirino or turn on Show over other apps)"))
            }
            "pet_apply" -> apply(context, args.optString("id"))
            "pet_settings" -> settings(context, args)
            "pet_import" -> {
                val (f, temp) = PackSource.file(context, args.optString("src"), PackLimits.ZIP_BYTES, ".zip")
                try {
                    val r = PetPacks.importZip(f)
                    if (args.optBoolean("apply", false)) apply(context, r.info.id)
                    json(report(r.info.id).put("replaced", r.replaced).put("warnings", JSONArray(r.warnings)))
                } finally {
                    if (temp) f.delete()
                }
            }
            "pet_export" -> {
                val id = args.optString("id")
                if (PetPacks.info(id) == null) return error("no pack \"$id\"")
                val out = args.optString("path").trim().ifEmpty { File(LocalEnvironmentManager.getHomeDir(context), "pets/$id.zip").path }
                val f = File(out)
                withContext(Dispatchers.IO) {
                    f.parentFile?.mkdirs()
                    f.outputStream().use { PetPacks.exportZip(id, it) }
                }
                json(JSONObject().put("saved", f.path).put("bytes", f.length()))
            }
            "pet_store_list" -> {
                PetStore.init(context)
                if (args.optBoolean("refresh", true)) PetStore.refresh()
                val packs = PetPacks.packs.value
                val only = args.optString("source")
                json(JSONObject().apply {
                    put("sources", JSONArray().apply {
                        PetStore.sources.value.forEach { s ->
                            val c = PetStore.catalogs.value[s.key]
                            put(JSONObject().put("key", s.key).put("name", s.name).put("link", s.page).put("pets", c?.entries?.size ?: 0)
                                .apply { c?.error?.let { put("error", it) } })
                        }
                    })
                    put("pets", JSONArray().apply {
                        PetStore.all(PetStore.catalogs.value, PetStore.sources.value.filter { only.isEmpty() || it.key == only }).forEach { e ->
                            put(JSONObject().put("id", e.id).put("name", e.name).put("version", e.version).put("description", e.description)
                                .put("authors", JSONArray(e.authors)).put("license", e.license).put("tags", JSONArray(e.tags))
                                .put("size_kb", e.size / 1024).put("source", e.source.key)
                                .put("state", PetStore.stateOf(e, packs).name.lowercase().let { if (it == "get") "not installed" else if (it == "other") "another pet with this id is installed" else it }))
                        }
                    })
                })
            }
            "pet_store_install" -> {
                PetStore.init(context)
                val id = args.optString("id")
                val src = args.optString("source")
                var all = PetStore.all(PetStore.catalogs.value, PetStore.sources.value)
                if (all.none { it.id == id }) {
                    PetStore.refresh()
                    all = PetStore.all(PetStore.catalogs.value, PetStore.sources.value)
                }
                val e = all.firstOrNull { it.id == id && (src.isEmpty() || it.source.key == src) } ?: return error("no pet \"$id\" in the store (see pet_store_list)")
                val r = PetStore.install(e).getOrElse { return error(it.message ?: it.javaClass.simpleName) }
                if (args.optBoolean("apply", false)) apply(context, r.info.id)
                json(report(r.info.id).put("version", e.version).put("replaced", r.replaced))
            }
            "pet_store_add_source" -> {
                PetStore.init(context)
                val s = PetStore.addSource(args.optString("link")).getOrElse { return error(it.message ?: "could not add it") }
                json(JSONObject().put("added", s.key).put("pets", PetStore.catalogs.value[s.key]?.entries?.size ?: 0))
            }
            "pet_delete" -> {
                val id = args.optString("id")
                if (!PetPacks.delete(id)) return error("no pack \"$id\"")
                val prefs = AuthPreferences(context)
                prefs.updatePetSettingsJson { old -> PetSettings.fromJson(old).let { if (it.kind == PetKind.PACK && it.packId == id) it.copy(kind = PetKind.GEMMY) else it }.toJson() }
                json(JSONObject().put("deleted", id))
            }
            else -> error("unknown tool $name")
        }
    } catch (e: PackError) {
        error("${e.code}: ${e.detail}")
    } catch (e: Throwable) {
        error(e.message ?: e.javaClass.simpleName)
    }

    // ------------------------------------------------------------------------------------------------ tools

    private suspend fun list(context: Context): JSONObject {
        val s = PetSettings.fromJson(AuthPreferences(context).petSettingsJson.first())
        return JSONObject().apply {
            put("in_use", if (s.kind == PetKind.PACK) s.packId else s.kind.id)
            put("drawn_pets", JSONArray().apply { PetKind.drawn.forEach { put(JSONObject().put("id", it.id).put("name", it.displayName).put("about", it.tag)) } })
            put("packs", JSONArray().apply {
                PetPacks.packs.value.forEach { p ->
                    put(JSONObject().put("id", p.id).put("name", p.name).put("author", p.author).put("license", p.license).put("animations", p.animations)
                        .put("frames", p.frames).put("memory_mb", "%.1f".format(p.bakedBytes / 1048576.0)).put("states", JSONArray(p.states.toList()))
                        .put("origin", p.origin).put("warnings", p.warnings.size))
                }
            })
        }
    }

    private fun get(id: String): JSONObject {
        val src = PetPacks.sourceJson(id) ?: throw PackError("not-found", "no pack \"$id\"")
        return report(id).put("pack_json", src)
    }

    /** What a pack shows for every state, reaction and move, its memory and how often its pictures change. */
    private fun report(id: String): JSONObject {
        val lp = PetPacks.load(id)
        val info = PetPacks.info(id)
        val o = JSONObject().put("id", id)
        if (info != null) o.put("name", info.name).put("memory_mb", "%.2f".format(info.bakedBytes / 1048576.0)).put("disk_kb", info.diskBytes / 1024)
            .put("distinct_pictures", info.cells)
        if (lp == null) return o.put("note", "still being prepared; ask again in a moment")
        val m = lp.manifest
        o.put("states", JSONObject().apply {
            for (s in PackStates.ALL) {
                val own = m.primary(s)
                put(s, when {
                    own != null -> own.name
                    else -> {
                        val borrowed = PackStates.FALLBACK[s]?.firstNotNullOfOrNull { m.primary(it) }
                        if (borrowed != null) "(borrows ${borrowed.name})" else "(idle)"
                    }
                })
            }
        })
        o.put("reactions", JSONObject().apply { for (r in PackStates.REACTIONS) put(r, m.reactions[r]?.joinToString(", ") ?: "(none: the body motion only)") })
        o.put("moves", JSONObject().apply { for (mv in PackStates.MOVES) m.ext.moves[mv]?.let { put(mv, it.joinToString(", ")) } })
        o.put("roam", m.roamAnim ?: "(none)")
        val rates = JSONObject()
        for ((n, a) in lp.index.anims) if (!a.still && a.totalMs > 0) rates.put(n, "%.1f/s".format(a.frames.size * 1000.0 / a.totalMs))
        o.put("picture_changes", rates)
        o.put("pixel_art", m.pixelArt)
        if (m.warnings.isNotEmpty()) o.put("warnings", JSONArray(m.warnings))
        return o
    }

    private suspend fun build(context: Context, args: JSONObject, update: Boolean): JSONObject {
        val id0 = args.optString("id").trim()
        val base = if (update) PetPacks.sourceJson(id0) ?: return error("no pack \"$id0\"") else null
        val baseDir = if (update) PetPacks.sourceDir(id0) else null
        val work = File(context.cacheDir, "pet-build-${System.nanoTime()}")
        try {
            val built = PackBuilder.build(context, args, base, baseDir, work)
            if (update) built.json.put("id", id0)
            val r = PetPacks.importFolder(work, built.json, "mcp")
            if (args.optBoolean("apply", !update)) apply(context, r.info.id)
            val out = report(r.info.id).put("replaced", r.replaced)
            if (r.warnings.isNotEmpty()) out.put("warnings", JSONArray(r.warnings))
            out.put("next", "Look at the picture below; fix with pet_update; show a state live with pet_play.")
            val png = if (args.optBoolean("preview", true)) preview(r.info.id, null, 8) else null
            return withImage(out, png)
        } finally {
            work.deleteRecursively()
        }
    }

    private suspend fun apply(context: Context, id: String): JSONObject {
        val prefs = AuthPreferences(context)
        val drawn = PetKind.drawn.firstOrNull { it.id == id }
        if (drawn == null && PetPacks.info(id) == null) return error("no pet \"$id\" (see pet_list)")
        prefs.updatePetSettingsJson { old ->
            val s = PetSettings.fromJson(old)
            (if (drawn != null) s.copy(kind = drawn) else s.withPack(id)).toJson()
        }
        prefs.setGemmyEnabled(true)
        prefs.setHasSeenGemmyIntro(true)
        withContext(Dispatchers.Main) { PetSession.hidden.value = false }
        return json(JSONObject().put("in_use", id))
    }

    private suspend fun settings(context: Context, a: JSONObject): JSONObject {
        val prefs = AuthPreferences(context)
        prefs.updatePetSettingsJson { old ->
            var s = PetSettings.fromJson(old)
            if (a.has("size")) s = s.copy(size = a.optDouble("size").toFloat().coerceIn(PetSettings.SIZES.start, PetSettings.SIZES.endInclusive))
            if (a.has("opacity")) s = s.copy(opacity = a.optDouble("opacity").toFloat().coerceIn(PetSettings.OPACITIES.start, PetSettings.OPACITIES.endInclusive))
            when (a.optString("working_animation")) {
                "full" -> s = s.copy(workAnim = WorkMode.FULL)
                "calm" -> s = s.copy(workAnim = WorkMode.CALM)
                "still" -> s = s.copy(workAnim = WorkMode.STILL)
            }
            if (a.has("speech")) s = s.copy(speech = a.optBoolean("speech"))
            if (a.has("effects")) s = s.copy(effects = a.optBoolean("effects"))
            if (a.has("haptics")) s = s.copy(haptics = a.optBoolean("haptics"))
            if (a.has("outside")) s = s.copy(outside = a.optBoolean("outside"))
            if (a.has("go_still_after")) s = s.copy(restAfterS = a.optInt("go_still_after").coerceAtLeast(0))
            val pack = a.optString("pack").ifBlank { s.packId }
            if (pack.isNotEmpty()) {
                var l = s.packLook(pack)
                if (a.has("nickname")) l = l.copy(nickname = a.optString("nickname").take(24))
                if (a.has("look")) l = l.copy(look = a.optInt("look").coerceIn(0, 8))
                if (a.has("hue")) l = l.copy(hue = a.optDouble("hue").toFloat().coerceIn(-180f, 180f))
                if (a.has("saturation")) l = l.copy(sat = a.optDouble("saturation").toFloat().coerceIn(0f, 2f))
                if (a.has("brightness")) l = l.copy(bright = a.optDouble("brightness").toFloat().coerceIn(-0.5f, 0.5f))
                if (a.has("speed")) l = l.copy(speed = a.optDouble("speed").toFloat().coerceIn(0.25f, 3f))
                if (a.has("mirror")) l = l.copy(mirror = a.optBoolean("mirror"))
                if (a.has("pack_size")) l = l.copy(size = a.optDouble("pack_size").toFloat().coerceIn(0.5f, 2f))
                s = s.withPackLook(pack, l)
            }
            s.toJson()
        }
        val s = PetSettings.fromJson(prefs.petSettingsJson.first())
        val l = s.packLook()
        return json(JSONObject().apply {
            put("in_use", if (s.kind == PetKind.PACK) s.packId else s.kind.id)
            put("size", s.size.toDouble()); put("opacity", s.opacity.toDouble())
            put("working_animation", listOf("full", "calm", "still")[s.workAnim])
            put("speech", s.speech); put("effects", s.effects); put("haptics", s.haptics); put("outside", s.outside)
            put("go_still_after", s.restAfterS)
            if (s.kind == PetKind.PACK) put("pack_look", JSONObject().put("nickname", l.nickname).put("look", l.look).put("hue", l.hue.toDouble())
                .put("saturation", l.sat.toDouble()).put("brightness", l.bright.toDouble()).put("speed", l.speed.toDouble()).put("mirror", l.mirror).put("pack_size", l.size.toDouble()))
        })
    }

    /** One row per animation: its distinct frames in order, drawn from the source sheets (pixel art with whole pixels). */
    private suspend fun preview(id: String, only: List<String>?, maxFrames: Int): ByteArray? = withContext(Dispatchers.IO) {
        val dir = PetPacks.sourceDir(id) ?: return@withContext null
        val m = runCatching { PackParser.parse(File(dir, "pack.json").readText()) }.getOrNull() ?: return@withContext null
        val anims = m.animations.values.filter { only == null || it.name in only }.take(24)
        if (anims.isEmpty()) return@withContext null
        val cellH = 96
        val labelW = 150
        val gap = 8
        val sx = cellH / max(1f, m.canvasH)
        val cellW = max(24, (m.canvasW * sx).roundToInt())
        val cols = min(maxFrames, anims.maxOf { a -> a.frames.map { it.cell }.distinct().size })
        val w = min(2000, labelW + cols * (cellW + gap) + gap)
        val h = min(3000, anims.size * (cellH + gap * 2) + gap)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(Color.rgb(236, 238, 244))
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 16f; color = Color.rgb(30, 30, 50) }
        val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f; color = Color.rgb(90, 90, 110) }
        val frame = Paint().apply { style = Paint.Style.STROKE; color = Color.rgb(200, 202, 214) }
        val px = Paint().apply { isFilterBitmap = !m.pixelArt }
        val sheets = HashMap<String, Bitmap?>()
        anims.forEachIndexed { row, a ->
            val y = gap + row * (cellH + gap * 2)
            c.drawText(a.name, 8f, y + 24f, text)
            c.drawText("${a.frames.size} f · ${a.totalMs} ms" + if (a.loop) "" else " · once", 8f, y + 44f, small)
            val sheet = sheets.getOrPut(a.sheet) { runCatching { BitmapFactory.decodeFile(File(dir, a.sheet).path) }.getOrNull() } ?: return@forEachIndexed
            val cells = a.frames.map { it.cell }.distinct().take(cols)
            cells.forEachIndexed { i, cell ->
                val x = labelW + gap + i * (cellW + gap)
                c.drawRect(RectF(x.toFloat(), y.toFloat(), (x + cellW).toFloat(), (y + cellH).toFloat()), frame)
                val src = Rect((cell % a.cols) * a.frameW, (cell / a.cols) * a.frameH, (cell % a.cols + 1) * a.frameW, (cell / a.cols + 1) * a.frameH)
                val dst = RectF(x + a.box.x * sx, y + a.box.y * sx, x + a.box.right * sx, y + a.box.bottom * sx)
                c.drawBitmap(sheet, src, dst, px)
            }
        }
        sheets.values.forEach { it?.recycle() }
        val bos = ByteArrayOutputStream()
        out.compress(Bitmap.CompressFormat.PNG, 100, bos)
        out.recycle()
        bos.toByteArray()
    }

    private const val FORMAT = """# AntiGem picture pets (pet packs)

A picture pet is a normal pet pack: pack.json + sprite sheets, the same schema-1 format as dsh-Go (so packs work in both apps), plus an optional "antigem" block. AntiGem keeps its own brain for every pet (drag, fling, tap, double-tap, long-press menu, waiting badge, the chat glance, sleep), so a pack only says which picture shows when.

## Make one: pet_create
Give "animations": name → frames. Ways to give frames (each animation picks one):
- pixels: {"frames": [["..kk..", ".kyyk.", ...], ...], "palette": {"k": "#222034", "y": "#fbf236"}} - one character per pixel, '.' and ' ' see-through. Best for pixel art made from text. Put a shared "palette" at the top level.
- svg: ["<svg viewBox='0 0 32 32'>…</svg>", ...] with top-level width/height (art px) and scale (picture px per art px, default 4).
- png: [path or https or data: URI, ...] - one picture per frame (same size).
- sheet: {"src": path, "frameW": 64, "frameH": 64, "cols": 8, "count": 12}.
- gif: path / apng: path - every frame and its delay.
Per animation: fps (default 8) or ms (number or list), loop (default true), order ([0,1,2,1] to reuse frames).
Name animations after what they are for and they are bound automatically: states (idle, thinking, working, juggling, sweeping, notification, attention, error, sleeping, waking), reactions (tapLeft, tapRight, tickle, annoyed, drag), moves (dance, special, eat, wave, hop, spin, yawn, look, love, happy, surprised, dizzy, angry), roam/walk.

## States (what the agents are doing; idle alone is enough, missing ones borrow a related one, then idle)
idle (nothing runs; holds still after a while, plays idle extras now and then) · thinking (model thinking) · working (tools run / reply streams; tiers by running chats 1/2/3+) · juggling (subagents) · sweeping (compacting) · notification (a chat waits for the user: approval or question) · attention (a turn finished, one-off) · error (a turn failed, one-off) · sleeping · waking (one-off) · carrying (unused).
Priority: error > notification > sweeping > attention > juggling > working > thinking > idle > sleeping.
"bonus": {"thinking": {"anims": ["think-in"], "chance": 1}} plays an intro clip when a state starts.
"tiers": {"working": [{"min": 3, "anim": "building"}, {"min": 1, "anim": "typing"}]}.

## Reactions (touch) and AntiGem moves
tapLeft / tapRight (tap on that half), tickle (3 quick taps or a double-tap), annoyed (5 quick taps), drag (while held). antigem.moves: dance (menu Dance), special (the signature move; antigem.special {name, emoji, anim, line}), eat (Treat; antigem.treat = emoji), wave, hop, spin, yawn, look (idle tricks), love/happy/surprised/dizzy/angry (moods).

## AntiGem extras ("antigem" block)
- lines: {"hello": ["Hop hop!"], "tap": [...], "work": [...], "done": [...], "waiting": ["{chat} needs you!"], "error": [...], "wake": [...], "name": ["I'm Bun 🐰"]}
- motion: {"bob": 1, "breathe": 1, "squash": 1, "tilt": 1, "spin": true, "shadow": 1, "size": 1}. Default: a pet with one idle picture gets all of these; an animated pack only light squash/tilt and no shadow (draw your own shadow, or set shadow).
- events: {"happy": [{"frame": 2, "fx": "hearts", "count": 4, "haptic": "light", "say": "Yay"}]} - things that happen when an animation reaches a frame.
- looks: [{"name": "Night", "hue": 200, "sat": 0.8, "bright": -0.1}] - colour versions without new pictures.
- emoji, tag, about.

## Sizes and the phone
The idle body (contentBox, measured from the first idle picture) is drawn about 53 dp tall at size 1. Art size is up to you: 24-64 px pixel art, or bigger smooth art with scale. Pixel art is drawn with whole pixels. Keep frame counts sensible: the phone wakes only when the picture changes, so 6-12 fps loops cost less than 20+ fps. Identical frames are stored once, so holding a pose by repeating a frame is free.

## The Pet Store
pet_store_list shows pets published on GitHub (the AntiGem Pets repository and any the user added); pet_store_install gets one. To publish a pet, the user adds it to a pet repository (see https://github.com/antigem/antigem_pets): pet_export gives the zip.

## Check it
pet_create returns what every state shows, warnings and a picture of the frames. Fix with pet_update (give only what changes, e.g. one animation). pet_play shows a state on the pet on screen. pet_export makes a zip to share (works in dsh-Go too).
"""
}
