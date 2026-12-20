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
import kotlinx.coroutines.delay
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
 * Kirino runs. A job that came due while Kirino was closed runs once when it next starts; further missed
 * occurrences are skipped, never replayed one by one.
 *
 * A prompt goes through [JarvisDriver] (into a chat by id, or a new background chat), a command through
 * [LocalEnvironmentManager] (the app's own Linux environment), so nothing here invents another runner.
 */
internal object AutomationScheduler {
    private const val TAG = "AutomationScheduler"
    private const val PREFS = "automation_jobs"
    private const val KEY = "jobs"
    private const val REQUEST = 7812
    /** The only action of our own alarm (the receiver also gets the system's boot/time broadcasts). */
    const val ACTION_ALARM = "ai.antigem.automation.ALARM"
    private const val MAX_JOBS = 50
    const val MIN_EVERY_MS = 60_000L
    /** How long a run may hold a job before another run may take it over (longer than a command's 5 min timeout). */
    internal const val LEASE_MS = 10 * 60_000L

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
        /** When a run leased it; 0 = free. A lease older than [LEASE_MS] belongs to a dead run and may be taken over. */
        val runningAt: Long = 0,
        val createdAt: Long,
        val runs: Int,
        val lastAt: Long,
        val lastResult: String,
    ) {
        fun toJson() = JSONObject()
            .put("id", id).put("name", name).put("action", action).put("payload", payload)
            .put("chat_id", chatId).put("agent", agent).put("trigger", trigger)
            .put("next_at", nextAt).put("running_at", runningAt).put("created_at", createdAt).put("runs", runs)
            .put("last_at", lastAt).put("last_result", lastResult)

        companion object {
            fun fromJson(o: JSONObject) = Job(
                id = o.optString("id"), name = o.optString("name"), action = o.optString("action"),
                payload = o.optString("payload"), chatId = o.optString("chat_id"), agent = o.optString("agent"),
                trigger = o.optJSONObject("trigger") ?: JSONObject(), nextAt = o.optLong("next_at"),
                runningAt = o.optLong("running_at"), createdAt = o.optLong("created_at"), runs = o.optInt("runs"),
                lastAt = o.optLong("last_at"), lastResult = o.optString("last_result")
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

    /** A job is due at its time, never early: a few seconds of slack ran a one-shot twice. */
    fun isDue(nextAt: Long, now: Long): Boolean = nextAt <= now

    /** When a job is worth waking for: its deadline, or the end of a live lease (never an alarm in a tight loop). */
    fun wakeAt(nextAt: Long, runningAt: Long): Long = if (runningAt > 0) runningAt + LEASE_MS else nextAt

    /**
     * The alarm fired: reserve what is due, run it, then arm the next one.
     *
     * Each due job is taken under the store lock before it runs: a one-shot is removed (it runs exactly once, never
     * again), a recurring job is leased ([Job.runningAt]) and its next time written, so two alarms (or the alarm and
     * the app-start path) never run the same occurrence twice. A recurring job cancelled after its lease is skipped,
     * and a lease left by a dead run is taken over after [LEASE_MS]. Runs in the app's [scope], never in the alarm
     * receiver, so a long command does not hold the receiver.
     */
    suspend fun runDue(context: Context) {
        val app = context.applicationContext
        val reserved = reserveDue(app, System.currentTimeMillis())
        if (reserved.isEmpty()) {
            arm(app)
            return
        }
        // the next job's alarm is set before a long run, not after it
        arm(app)
        for (job in reserved) {
            // a recurring job can still be cancelled while it waits; a one-shot was consumed by the reservation
            if (job.trigger.optString("type") != "at" && !stillReserved(app, job)) continue
            val result = try {
                runJob(app, job)
            } catch (t: Throwable) {
                Log.w(TAG, "job ${job.id} failed", t)
                "failed: ${t.message ?: t.javaClass.simpleName}"
            }
            complete(app, job, result)
        }
        arm(app)
    }

    /**
     * Takes every job whose time is now, under the store lock, before anything runs:
     * - a one-shot is removed at once, so it can never run twice (its run is the only one);
     * - a recurring job gets a lease ([Job.runningAt]) and its next time is written at once, so no second alarm
     *   can take the same occurrence.
     * A live lease is left alone; a stale one is taken over.
     */
    @Synchronized
    private fun reserveDue(context: Context, now: Long): List<Job> {
        val taken = mutableListOf<Job>()
        val kept = mutableListOf<Job>()
        for (job in read(context)) {
            val leased = job.runningAt > 0 && now - job.runningAt < LEASE_MS
            if (!isDue(job.nextAt, now) || leased) {
                kept += job
                continue
            }
            taken += job
            if (job.trigger.optString("type") == "at") continue // consumed, exactly once
            val next = nextAfter(job.trigger, now)
            if (next != null) kept += job.copy(nextAt = next, runningAt = now)
        }
        if (taken.isNotEmpty()) write(context, kept)
        return taken
    }

    /** The job is still the one this run leased: a cancel in between removes it from the store. */
    @Synchronized
    private fun stillReserved(context: Context, job: Job): Boolean =
        read(context).any { it.id == job.id && it.runningAt == job.runningAt }

    /** The run ended: clear the lease and count it. Its next time was written when it was reserved. */
    @Synchronized
    private fun complete(context: Context, job: Job, result: String) {
        val all = read(context)
        val index = all.indexOfFirst { it.id == job.id && it.runningAt == job.runningAt }
        if (index < 0) return // one-shot already consumed, cancelled, or taken over while it ran
        val now = System.currentTimeMillis()
        all[index] = all[index].copy(
            runningAt = 0, runs = all[index].runs + 1, lastAt = now, lastResult = result.take(500)
        )
        write(context, all)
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

    // ------------------------------------------------------------------ the alarm

    private fun pending(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, REQUEST, Intent(context, AutomationAlarmReceiver::class.java).setAction(ACTION_ALARM),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    /** One alarm at the earliest next time (none: cancel it). A leased job wakes at the end of its lease, not now. */
    @Synchronized
    fun arm(context: Context) {
        val app = context.applicationContext
        val am = app.getSystemService(AlarmManager::class.java) ?: return
        val pi = pending(app)
        val next = jobs(app).minOfOrNull { wakeAt(it.nextAt, it.runningAt) }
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

    /**
     * Boot, clock or time-zone change, app update: stored deadlines stay exactly as stored (nothing is dropped,
     * no interval restarts). An overdue job gets an alarm in the past, which Android delivers at once, so it is
     * processed before any next time is computed.
     */
    fun rearm(context: Context) = arm(context.applicationContext)

    /**
     * App start: stored deadlines stay as stored too. Overdue jobs are processed now, briefly waiting for the chats
     * when a prompt is among them (this runs before the chat screen attaches), then the alarm is set.
     */
    fun start(context: Context) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        val all = jobs(app)
        if (all.none { isDue(it.nextAt, now) }) {
            arm(app)
            return
        }
        scope.launch {
            if (all.any { isDue(it.nextAt, now) && it.action == "prompt" }) {
                val deadline = System.currentTimeMillis() + 20_000
                while (!JarvisController.isAttached && System.currentTimeMillis() < deadline) delay(500)
            }
            runDue(app)
        }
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
                Cron.parse(cron) ?: error("Bad cron \"$cron\": ${Cron.errorOf(cron) ?: "check its 5 fields (minute hour day month weekday)"}.")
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
            val ms = unitMs(m.groupValues[2]) ?: return null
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
        val ms = unitMs(m.groupValues[2]) ?: return null
        return (n * ms).takeIf { it >= MIN_EVERY_MS }
    }

    /** The exact length of a unit; "month" is not a minute, so it is refused. */
    private fun unitMs(unit: String): Long? = when (unit) {
        "s", "sec", "secs", "second", "seconds" -> 1_000L
        "m", "min", "mins", "minute", "minutes" -> 60_000L
        "h", "hr", "hrs", "hour", "hours" -> 3_600_000L
        "d", "day", "days" -> 86_400_000L
        else -> null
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
            fun parse(expr: String): Cron? = runCatching { strict(expr) }.getOrNull()

            /** Why [expr] is not a cron, for the tool's error message (null: it is one). */
            fun errorOf(expr: String): String? = runCatching { strict(expr) }.exceptionOrNull()?.message

            private fun strict(expr: String): Cron {
                val parts = expr.trim().split(Regex("\\s+"))
                require(parts.size == 5) { "it needs 5 fields: minute hour day month weekday" }
                val minutes = field(parts[0], 0, 59)
                val hours = field(parts[1], 0, 23)
                val days = field(parts[2], 1, 31)
                val months = field(named(parts[3], MONTHS, base = 1), 1, 12)
                val dowSpec = named(parts[4], WEEKDAYS)
                val rawDow = field(dowSpec, 0, 7)
                val weekdays = BooleanArray(7) { rawDow[it] || (it == 0 && rawDow[7]) }
                return Cron(minutes, hours, days, months, weekdays,
                    domRestricted = parts[2] != "*", dowRestricted = dowSpec != "*")
            }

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
                    val step = when (val raw = stepText) {
                        null -> 1
                        // a malformed step must not quietly mean "every minute"
                        else -> raw.toIntOrNull() ?: throw IllegalArgumentException("\"$raw\" is not a step number in \"$spec\"")
                    }
                    require(step > 0) { "the step in \"$spec\" must be at least 1" }
                    val (lo, hi) = when {
                        range == "*" -> min to max
                        "-" in range -> range.substringBefore("-").toInt() to range.substringAfter("-").toInt()
                        else -> range.toInt().let { it to it }
                    }
                    require(lo in min..max && hi in min..max && lo <= hi) { "\"$spec\" is out of $min..$max" }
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

/**
 * The single alarm of [AutomationScheduler]; also re-arms after a reboot or a clock change.
 *
 * The run is handed to the app's own scope instead of being awaited here: a command may take minutes, far longer
 * than a broadcast receiver (or `goAsync`) may live.
 */
class AutomationAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> AutomationScheduler.rearm(app)
            // our own alarm only: another app can't force a run with an explicit broadcast
            AutomationScheduler.ACTION_ALARM -> AutomationScheduler.scope.launch { AutomationScheduler.runDue(app) }
            else -> Unit
        }
    }
}
