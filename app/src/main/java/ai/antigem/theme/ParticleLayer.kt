package ai.antigem.theme

import org.json.JSONArray
import org.json.JSONObject

/** A bounded drawing recipe. No code, asset paths or network references. */
data class ParticleLayer(
    val shape: String = "orb", val motion: String = "float", val count: Int = 16,
    val seed: Int = 0, val angle: Float = 90f, val cycles: Int = 1,
    val radius: Float = 2f, val length: Float = 12f, val alpha: Float = .3f,
    val tint: String? = null, val glow: Float = 0f
) {
    internal val argb = tint?.removePrefix("#")?.toLongOrNull(16)?.let { (it or 0xff000000L).toInt() }
    internal val dx = kotlin.math.cos(angle * (kotlin.math.PI / 180)).toFloat()
    internal val dy = kotlin.math.sin(angle * (kotlin.math.PI / 180)).toFloat()
    internal fun particles(density: Float) = kotlin.math.round(count * density).toInt().coerceIn(1, 40)

    fun json() = JSONObject().put("shape", shape).put("motion", motion).put("count", count)
        .put("seed", seed).put("angle", angle).put("cycles", cycles).put("radius", radius)
        .put("length", length).put("alpha", alpha).put("tint", tint).put("glow", glow)

    companion object {
        val shapes = listOf("orb", "ring", "streak", "cross", "diamond")
        val motions = listOf("float", "flow", "orbit", "pulse")
        val defaults = listOf(ParticleLayer(glow = .5f), ParticleLayer("streak", "flow", 20, 42, 104f, radius = .6f))
        private val bounds = mapOf("count" to (1..40), "seed" to (0..65535), "angle" to (0..360),
            "cycles" to (1..6), "radius" to (0..16), "length" to (1..64), "alpha" to (0..1), "glow" to (0..1))
        fun schema() = JSONObject().put("type", "array").put("minItems", 1).put("maxItems", 3)
            .put("items", JSONObject().put("type", "object").put("additionalProperties", false)
                .put("properties", JSONObject().apply {
                    put("shape", JSONObject().put("type", "string").put("enum", JSONArray(shapes)))
                    put("motion", JSONObject().put("type", "string").put("enum", JSONArray(motions)))
                    put("tint", JSONObject().put("type", "string").put("pattern", "^#[0-9a-fA-F]{6}$"))
                    bounds.forEach { (key, range) ->
                        put(key, JSONObject().put("type", if (key in listOf("seed","cycles","count")) "integer" else "number")
                            .put("minimum", range.first).put("maximum", range.last))
                    }
                }))
        fun parse(array: JSONArray): List<ParticleLayer> {
            require(array.length() in 1..3) { "Expected 1–3 layers" }
            return List(array.length()) { index ->
                val o = array.getJSONObject(index)
                fun number(k: String, default: Float): Float {
                    if (!o.has(k)) return default
                    val v = (o.get(k) as? Number)?.toDouble() ?: error("$k must be numeric")
                    val range = bounds.getValue(k)
                    require(v >= range.first && v <= range.last) { "$k outside $range" }
                    if (k in listOf("seed","cycles","count")) require(v == v.toInt().toDouble()) { "$k must be integral" }
                    return v.toFloat()
                }
                o.keys().forEach { require(it in bounds || it in listOf("shape", "motion", "tint")) { "Unknown layer field $it" } }
                val shape = o.optString("shape", "orb")
                val motion = o.optString("motion", "float")
                require(shape in shapes && motion in motions) { "Invalid shape or motion" }
                val tint = if (o.has("tint")) requireNotNull(SurfaceStyle.normalizeTintColor(o.optString("tint"))) { "Expected #RRGGBB" } else null
                ParticleLayer(shape, motion, number("count",16f).toInt(), number("seed",0f).toInt(),
                    number("angle",90f), number("cycles",1f).toInt(), number("radius",2f),
                    number("length",12f), number("alpha",.3f), tint, number("glow",0f))
            }
        }
    }
}
