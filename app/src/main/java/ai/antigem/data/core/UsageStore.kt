package ai.antigem.data.core

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/** Tokens one harness used with one model on a day. */
data class UsageTotal(val agent: String, val model: String, val tokens: Long)

/** One day's tokens per harness, for the 7-day stacked bars. */
data class UsageDay(val date: String, val byHarness: Map<String, Long>) {
    val total: Long get() = byHarness.values.sum()
}

private data class UsageRow(val date: String, val agent: String, val model: String, val tokens: Long)

/**
 * Daily token usage, by date, harness and model. Backends call [record]; the UI reads [todayTotals] and
 * [last7DaysByHarness]. Kept lightly in SharedPreferences as one JSON array, pruned to the last [KEEP_DAYS] days.
 */
object UsageStore {
    private const val PREFS = "core_usage"
    private const val KEY_ROWS = "rows"
    private const val KEEP_DAYS = 30
    private const val UNKNOWN = "unknown"

    private val lock = Any()
    private var sp: SharedPreferences? = null
    private var rows: List<UsageRow> = emptyList()

    /** Loads the saved usage once; safe to call again. */
    fun init(context: Context) = synchronized(lock) {
        if (sp != null) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        sp = prefs
        rows = load(prefs.getString(KEY_ROWS, null))
        pruneLocked()
    }

    /** Adds [tokens] to [agent] / [model] on [date] (today by default). Zero or negative counts are ignored. */
    fun record(agent: String, model: String, tokens: Long, date: String = today()) {
        if (tokens <= 0) return
        synchronized(lock) {
            val a = agent.trim().ifBlank { UNKNOWN }
            val m = model.trim().ifBlank { UNKNOWN }
            val match: (UsageRow) -> Boolean = { it.date == date && it.agent == a && it.model == m }
            rows = if (rows.any(match)) {
                rows.map { if (match(it)) it.copy(tokens = it.tokens + tokens) else it }
            } else {
                rows + UsageRow(date, a, m, tokens)
            }
            pruneLocked()
            persistLocked()
        }
    }

    /** Today's tokens split by harness and model, largest first. */
    fun todayTotals(): List<UsageTotal> = synchronized(lock) {
        val date = today()
        rows.filter { it.date == date }
            .groupBy { it.agent to it.model }
            .map { (key, list) -> UsageTotal(key.first, key.second, list.sumOf { it.tokens }) }
            .sortedWith(compareByDescending<UsageTotal> { it.tokens }.thenBy { it.agent }.thenBy { it.model })
    }

    /** The last seven days, oldest first, each with its per-harness totals. */
    fun last7DaysByHarness(): List<UsageDay> = synchronized(lock) {
        val now = LocalDate.now()
        (6 downTo 0).map { back ->
            val date = now.minusDays(back.toLong()).toString()
            UsageDay(
                date = date,
                byHarness = rows.filter { it.date == date }
                    .groupBy { it.agent }
                    .mapValues { (_, list) -> list.sumOf { it.tokens } }
            )
        }
    }

    /** Removes every stored day (a Settings reset, tests). */
    fun clear() = synchronized(lock) {
        rows = emptyList()
        persistLocked()
    }

    // ---------------------------------------------------------------- storage

    private fun today(): String = LocalDate.now().toString()

    private fun pruneLocked() {
        val cutoff = LocalDate.now().minusDays((KEEP_DAYS - 1).toLong()).toString()
        rows = rows.filter { it.date >= cutoff }
    }

    private fun persistLocked() {
        val array = JSONArray()
        rows.forEach { row ->
            array.put(JSONObject().put("d", row.date).put("a", row.agent).put("m", row.model).put("t", row.tokens))
        }
        sp?.edit()?.putString(KEY_ROWS, array.toString())?.apply()
    }

    private fun load(raw: String?): List<UsageRow> {
        if (raw.isNullOrBlank()) return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val date = o.optString("d").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val tokens = o.optLong("t")
            if (tokens <= 0) return@mapNotNull null
            UsageRow(
                date = date,
                agent = o.optString("a").ifBlank { UNKNOWN },
                model = o.optString("m").ifBlank { UNKNOWN },
                tokens = tokens
            )
        }
    }
}
