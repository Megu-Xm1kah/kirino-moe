package ai.antigem.data.automation

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import ai.antigem.data.jarvis.JarvisController
import ai.antigem.data.jarvis.JarvisDriver
import ai.antigem.data.local.LocalEnvironmentManager
import ai.antigem.domain.model.AgentKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * The scheduler behind `automation_mcp`'s `schedule_*` tools: a small persisted list of jobs, each a prompt or a
 * shell command that runs once (`at`), on an interval (`every`) or on a 5-field cron, and one AlarmManager alarm at
 * the earliest next time. It follows the app's existing alarm pattern ([ai.antigem.data.teams.timers.RoutineAlarm],
 * [ai.antigem.data.miniapps.MiniAppScheduler]): exact when Android allows it, otherwise inexact, and only while
 * Kirino runs. A time missed while Kirino was closed is skipped, never replayed.
 *
 * A prompt goes through [JarvisDriver] (into a chat by id, or a new background chat), a command through
 * [LocalEnvironmentManager] (the app's own Linux environment), so nothing here invents another runner.
 */
internal object AutomationScheduler {
    private const val TAG = "AutomationScheduler"
    private const val PREFS = "automation_jobs"
    private const val KEY = "jobs"
    private const val REQUEST = 7812
    private const val MAX_JOBS = 50
    const val MIN_EVERY_MS = 60_000L

    /** For the alarm receiver: it runs the due jobs off the main thread. */
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val isoFormat = DateTimeFormatter.ISO_OFFSET_DATE_TIME

    data class Job(
        val id: String,
        val name: String,
        /** prompt or command. */
        val action: String,
        /** The prompt text or the shell command. */
        val payload: String,
        /** A prompt's target chat ("" = start a new chat). */
        val chatId: String,
        /** The agent a new chat runs on. */
        val agent: String,
        val trigger: JSONObject,
        val nextAt: Long,
        val createdAt: Long,
        val runs: Int,
        val lastAt: Long,
        val lastResult: String,
    ) {
        fun toJson() = JSONObject()
            .put("id", id).put("name", name).put("action", action).put("payload", payload)
            .put("chat_id", chatId).put("agent", agent).put("trigger", trigger)
            .put("next_at", nextAt).put("created_at", createdAt).put("runs", runs)
            .put("last_at", lastAt).put("last_result", lastResult)

        companion object {
            fun fromJson(o: JSONObject) = Job(
                id = o.optString("id"), name = o.optString("name"), action = o.optString("action"),
                payload = o.optString("payload"), chatId = o.optString("chat_id"), agent = o.optString("agent"),
                trigger = o.optJSONObject("trigger") ?: JSONObject(), nextAt = o.optLong("next_at"),
                createdAt = o.optLong("created_at"), runs = o.optInt("runs"), lastAt = o.optLong("last_at"),
                lastResult = o.optString("last_result")
            )
        }
    }

    // ------------------------------------------------------------------ the store

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun read(context: Context): MutableList<Job> {
        val raw = prefs(context).getString(KEY, null) ?: return mutableListOf()
        val arr = runCatching { JSONArray(raw) }.getOrElse {
            Log.w(TAG, "the job list is unreadable, starting over: ${it.message}")
            return mutableListOf()
        }
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(Job::fromJson) }.toMutableList()
    }

    private fun write(context: Context, jobs: List<Job>) {
        val arr = JSONArray()
        jobs.forEach { arr.put(it.toJson()) }
        prefs(context).edit().putString(KEY, arr.toString()).apply()
    }

    @Synchronized
    fun jobs(context: Context): List<Job> = read(context).sortedBy { it.nextAt }

    // ------------------------------------------------------------------ the tools

    /** `schedule_create`: validate, store, arm. Throws with a readable message on a bad argument. */
    @Synchronized
    fun create(context: Context, args: JSONObject): JSONObject {
        val action = args.optString("action").trim().lowercase()
        require(action == "prompt" || action == "command") { "action must be prompt or command." }
        val payload = (if (action == "prompt") args.optString("prompt") else args.optString("command")).trim()
        require(payload.isNotBlank()) { if (action == "prompt") "Pass prompt: what to send." else "Pass command: what to run." }
        val trigger = parseTrigger(args) ?: error("Pass one of at (once), every (an interval) or cron (5 fields).")
        val now = System.currentTimeMillis()
        val next = nextAfter(trigger, now) ?: error("That time is in the past. Give a time in the future.")
        val all = read(context)
        require(all.size < MAX_JOBS) { "There are already $MAX_JOBS jobs; cancel one first." }
        val job = Job(
            id = "job_" + UUID.randomUUID().toString().replace("-", "").take(12),
            name = args.optString("name").trim().ifBlank { payload.lineSequence().first().take(60) },
            action = action, payload = payload,
            chatId = args.optString("chat_id").trim(), agent = args.optString("agent").trim().ifBlank { "opencode" },
            trigger = trigger, nextAt = next, createdAt = now, runs = 0, lastAt = 0, lastResult = ""
        )
        all += job
        write(context, all)
        arm(context)
        return describe(job, now)
    }

    /** `schedule_list`: every pending job, soonest first, with its next time. */
    @Synchronized
    fun list(context: Context): JSONObject {
        val now = System.currentTimeMillis()
        val all = jobs(context)
        return JSONObject().put("now", iso(now)).put("count", all.size).put("jobs", JSONArray().apply {
            all.forEach { put(describe(it, now)) }
        })
    }

    /** `schedule_cancel`: remove one job by id. */
    @Synchronized
    fun cancel(context: Context, id: String): JSONObject {
        require(id.isNotBlank()) { "Pass id: the job to cancel. schedule_list gives the ids." }
        val all = read(context)
        val removed = all.firstOrNull { it.id == id } ?: return JSONObject().put("id", id).put("removed", false)
            .put("note", "No job with that id. schedule_list gives the ids.")
        all.remove(removed)
        write(context, all)
        arm(context)
        return JSONObject().put("id", id).put("removed", true).put("name", removed.name)
    }

    private fun describe(job: Job, now: Long) = JSONObject()
        .put("id", job.id).put("name", job.name).put("action", job.action)
        .put(if (job.action == "prompt") "prompt" else "command", job.payload)
        .put("trigger", triggerText(job.trigger))
        .put("next_at", iso(job.nextAt))
        .put("next_in_seconds", ((job.nextAt - now) / 1000).coerceAtLeast(0))
        .put("runs", job.runs)
        .apply {
            if (job.action == "prompt") {
                put("chat_id", job.chatId)
                if (job.chatId.isBlank()) put("agent", job.agent)
            }
            if (job.lastAt > 0) put("last_at", iso(job.lastAt)).put("last_result", job.lastResult)
        }

    private fun triggerText(t: JSONObject): String = when (t.optString("type")) {
        "at" -> "once at " + iso(t.optLong("at"))
        "every" -> "every " + humanDuration(t.optLong("every"))
        "cron" -> "cron ${t.optString("cron")} (${t.optString("zone")})"
        else -> t.optString("type")
    }

    private fun humanDuration(ms: Long): String = when {
        ms % 86_400_000L == 0L -> "${ms / 86_400_000L} days"
        ms % 3_600_000L == 0L -> "${ms / 3_600_000L} hours"
        ms % 60_000L == 0L -> "${ms / 60_000L} minutes"
        else -> "${ms / 1000} seconds"
    }

    // ------------------------------------------------------------------ firing

    /** The alarm fired: run what is due, then arm the next one. */
    suspend fun runDue(context: Context) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        val due = jobs(app).filter { it.nextAt <= now + 5_000 }
        for (job in due) {
            val result = try {
                runJob(app, job)
            } catch (t: Throwable) {
                Log.w(TAG, "job ${job.id} failed", t)
                "failed: ${t.message ?: t.javaClass.simpleName}"
            }
            finish(app, job, result)
        }
        arm(app)
    }

    private suspend fun runJob(context: Context, job: Job): String = when (job.action) {
        "prompt" -> {
            check(JarvisController.isAttached) { "the app's chats are not ready" }
            if (job.chatId.isNotBlank()) {
                JarvisDriver.send(job.chatId, job.payload).getOrThrow()
                "sent to chat ${job.chatId}"
            } else {
                val id = JarvisDriver.create(agentOf(job.agent), job.payload)
                "started chat $id"
            }
        }
        "command" -> {
            val result = LocalEnvironmentManager.executeCommand(job.payload, context, timeoutSeconds = 300)
            if (result.exitCode != 0) error("exit ${result.exitCode}: ${result.output.takeLast(300)}")
            "exit 0" + result.output.takeLast(300).trim().takeIf { it.isNotEmpty() }?.let { ": $it" }.orEmpty()
        }
        else -> error("unknown action ${job.action}")
    }

    private fun agentOf(name: String): AgentKind =
        AgentKind.entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: AgentKind.OPENCODE

    @Synchronized
    private fun finish(context: Context, job: Job, result: String) {
        val all = read(context)
        val index = all.indexOfFirst { it.id == job.id }
        if (index < 0) return // cancelled while it ran
        val now = System.currentTimeMillis()
        val next = nextAfter(job.trigger, now)
        if (next == null) all.removeAt(index)
        else all[index] = all[index].copy(nextAt = next, runs = all[index].runs + 1, lastAt = now, lastResult = result.take(500))
        write(context, all)
    }

    // ------------------------------------------------------------------ the alarm

    private fun pending(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, REQUEST, Intent(context, AutomationAlarmReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    /** One alarm at the earliest next job (none: cancel it). */
    fun arm(context: Context) {
        val app = context.applicationContext
        val am = app.getSystemService(AlarmManager::class.java) ?: return
        val pi = pending(app)
        val next = jobs(app).minOfOrNull { it.nextAt }
        if (next == null) {
            am.cancel(pi)
            return
        }
        val exact = android.os.Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        runCatching {
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi)
        }.onFailure { Log.w(TAG, "arming failed: ${it.message}") }
    }

    /** Recompute next times from now and arm (boot, clock or time-zone change, app update). */
    @Synchronized
    fun rearm(context: Context) {
        val now = System.currentTimeMillis()
        val all = read(context).mapNotNull { job ->
            val next = nextAfter(job.trigger, now) ?: return@mapNotNull null
            job.copy(nextAt = next)
        }
        write(context, all)
        arm(context)
    }

    // ------------------------------------------------------------------ triggers

    fun parseTrigger(args: JSONObject): JSONObject? {
        val at = args.optString("at").trim()
        val every = args.optString("every").trim()
        val cron = args.optString("cron").trim()
        require(listOf(at, every, cron).count { it.isNotBlank() } <= 1) { "Pass only one of at, every or cron." }
        val zone = args.optString("timezone").trim().ifBlank { ZoneId.systemDefault().id }
        return when {
            at.isNotBlank() -> JSONObject().put("type", "at")
                .put("at", parseAt(at, ZoneId.of(zone)) ?: error("Can't read \"$at\". Use an ISO time or \"in 10 minutes\"."))
            every.isNotBlank() -> JSONObject().put("type", "every")
                .put("every", parseEvery(every) ?: error("Can't read \"$every\". Use e.g. \"30 minutes\" or \"2 hours\"."))
            cron.isNotBlank() -> {
                Cron.parse(cron) ?: error("\"$cron\" is not a 5-field cron (minute hour day month weekday).")
                JSONObject().put("type", "cron").put("cron", cron).put("zone", zone)
            }
            else -> null
        }
    }

    /** The next time after [after] for a trigger; null when a one-shot is done. */
    fun nextAfter(trigger: JSONObject, after: Long): Long? = when (trigger.optString("type")) {
        "at" -> trigger.optLong("at").takeIf { it > after }
        "every" -> trigger.optLong("every").takeIf { it > 0 }?.let { after + it }
        "cron" -> Cron.parse(trigger.optString("cron"))
            ?.next(after, runCatching { ZoneId.of(trigger.optString("zone")) }.getOrDefault(ZoneId.systemDefault()))
        else -> null
    }

    /** An instant, a wall-clock time (in [zone]), or "in 10 minutes" / "in 2 hours" / "in 1 day". */
    fun parseAt(value: String, zone: ZoneId, now: Long = System.currentTimeMillis()): Long? {
        val v = value.trim()
        RELATIVE.matchEntire(v.lowercase())?.let { m ->
            val n = m.groupValues[1].toLongOrNull() ?: return null
            val unit = m.groupValues[2]
            val ms = when {
                unit.startsWith("s") -> 1_000L
                unit.startsWith("m") -> 60_000L
                unit.startsWith("h") -> 3_600_000L
                unit.startsWith("d") -> 86_400_000L
                else -> return null
            }
            return now + n * ms
        }
        if (v.all { it.isDigit() }) return v.toLongOrNull()?.takeIf { it > 1_000_000_000_000 }
        runCatching { Instant.parse(v).toEpochMilli() }.getOrNull()?.let { return it }
        runCatching { java.time.OffsetDateTime.parse(v).toInstant().toEpochMilli() }.getOrNull()?.let { return it }
        runCatching { LocalDateTime.parse(v).atZone(zone).toInstant().toEpochMilli() }.getOrNull()?.let { return it }
        runCatching { LocalDate.parse(v).atStartOfDay(zone).toInstant().toEpochMilli() }.getOrNull()?.let { return it }
        return null
    }

    /** "90 seconds", "5 minutes", "2 hours", "1 day" (or 30m / 2h). At least [MIN_EVERY_MS]. */
    fun parseEvery(value: String): Long? {
        val v = value.trim().lowercase()
        val m = Regex("^(\\d+)\\s*([a-z]+)$").matchEntire(v) ?: return null
        val n = m.groupValues[1].toLongOrNull() ?: return null
        val unit = m.groupValues[2]
        val ms = when {
            unit.startsWith("s") -> 1_000L
            unit.startsWith("m") -> 60_000L
            unit.startsWith("h") -> 3_600_000L
            unit.startsWith("d") -> 86_400_000L
            else -> return null
        }
        return (n * ms).takeIf { it >= MIN_EVERY_MS }
    }

    private val RELATIVE = Regex("^in\\s+(\\d+)\\s*([a-z]+)$")

    fun iso(millis: Long): String = isoFormat.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))

    /**
     * A 5-field cron (minute hour day-of-month month day-of-week), `*`, lists, ranges and steps. Day-of-month and
     * day-of-week are OR'ed when both are restricted, as in Vixie cron. Sunday is 0 (7 is accepted).
     */
    internal class Cron private constructor(
        private val minutes: BooleanArray,
        private val hours: BooleanArray,
        private val days: BooleanArray,
        private val months: BooleanArray,
        private val weekdays: BooleanArray,
        private val domRestricted: Boolean,
        private val dowRestricted: Boolean
    ) {
        private fun dayMatches(dom: Int, dow: Int): Boolean {
            val d = days[dom]
            val w = weekdays[dow]
            return when {
                domRestricted && dowRestricted -> d || w
                domRestricted -> d
                dowRestricted -> w
                else -> true
            }
        }

        fun next(after: Long, zone: ZoneId): Long? {
            var day = Instant.ofEpochMilli(after).atZone(zone).toLocalDate()
            repeat(366 * 8) {
                if (months[day.monthValue] && dayMatches(day.dayOfMonth, day.dayOfWeek.value % 7)) {
                    for (h in 0..23) {
                        if (!hours[h]) continue
                        for (m in 0..59) {
                            if (!minutes[m]) continue
                            val t = day.atTime(h, m).atZone(zone).toInstant().toEpochMilli()
                            if (t > after) return t
                        }
                    }
                }
                day = day.plusDays(1)
            }
            return null
        }

        companion object {
            fun parse(expr: String): Cron? = runCatching {
                val parts = expr.trim().split(Regex("\\s+"))
                require(parts.size == 5) { "5 fields" }
                val minutes = field(parts[0], 0, 59)
                val hours = field(parts[1], 0, 23)
                val days = field(parts[2], 1, 31)
                val months = field(named(parts[3], MONTHS, base = 1), 1, 12)
                val dowSpec = named(parts[4], WEEKDAYS)
                val rawDow = field(dowSpec, 0, 7)
                val weekdays = BooleanArray(7) { rawDow[it] || (it == 0 && rawDow[7]) }
                Cron(minutes, hours, days, months, weekdays,
                    domRestricted = parts[2] != "*", dowRestricted = dowSpec != "*")
            }.getOrNull()

            private val WEEKDAYS = listOf("sun", "mon", "tue", "wed", "thu", "fri", "sat")
            private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

            /** `mon-fri` / `jan,mar` → the numbers the field parser reads. */
            private fun named(spec: String, names: List<String>, base: Int = 0): String {
                var s = spec.lowercase()
                names.forEachIndexed { i, n -> s = s.replace(n, (i + base).toString()) }
                return s
            }

            private fun field(spec: String, min: Int, max: Int): BooleanArray {
                val out = BooleanArray(max + 1)
                for (part in spec.split(",")) {
                    val (range, stepText) = part.split("/").let { it[0] to it.getOrNull(1) }
                    val step = stepText?.toIntOrNull() ?: 1
                    require(step > 0) { "step" }
                    val (lo, hi) = when {
                        range == "*" -> min to max
                        "-" in range -> range.substringBefore("-").toInt() to range.substringAfter("-").toInt()
                        else -> range.toInt().let { it to it }
                    }
                    require(lo in min..max && hi in min..max && lo <= hi) { "$spec out of $min..$max" }
                    var v = lo
                    while (v <= hi) {
                        out[v] = true
                        v += step
                    }
                }
                return out
            }
        }
    }
}

/** The single alarm of [AutomationScheduler]; also rearms after a reboot or a clock change. */
class AutomationAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> AutomationScheduler.rearm(app)
            else -> {
                val done = goAsync()
                AutomationScheduler.scope.launch {
                    try {
                        AutomationScheduler.runDue(app)
                    } finally {
                        done.finish()
                    }
                }
            }
        }
    }
}
